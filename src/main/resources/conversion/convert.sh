#!/bin/bash
# Converts one video to a Chromecast-compatible MP4 and checks the result. Runs inside the ffmpeg job started by
# FfmpegVideoConverter. The original is deleted once this exits 0, so every doubt about the output must exit non-zero.
#
# The output has no subtitles. An English text track of the input is saved next to it (see save_subtitles), and the app
# stores that in its database.
#
# Usage: convert.sh INPUT OUTPUT PREFERRED_LANGUAGES
#   PREFERRED_LANGUAGES: comma-separated audio language codes, best first (e.g. "spa,es,eng,en")
set -uo pipefail

input="$1"
output="$2"
languages="$3"
subtitles="${output%.partial~}.vtt.partial~" # MediaJobService expects this name

fail() { echo "CONVERSION REJECTED: $*" >&2; exit 1; }
# Not worth a retry: FfmpegVideoConverter tells Kubernetes to give up on this exit code.
reject() { echo "CONVERSION REJECTED: $*" >&2; exit 65; }

# Read and write as the owner of the input file (like the image's own entrypoint), for NFS permissions.
as_owner=()
if command -v s6-setuidgid > /dev/null; then
    as_owner=(s6-setuidgid "$(stat -c '%u:%g' "$input")") || fail "cannot read $input"
fi

probe() { "${as_owner[@]}" ffprobe -v error "$@"; }

# Prints the index of the best audio stream: not a commentary/description track, then preferred language, then the
# file's default track, then most channels. Prints nothing when there is no audio.
select_audio() {
    probe -select_streams a -of compact=p=0 \
        -show_entries stream=index,channels:stream_disposition=default,comment,visual_impaired:stream_tags=language,title \
        "$1" | awk -F'|' -v languages="$languages" '
        BEGIN { n = split(tolower(languages), wanted, ",") }
        /^index=/ {
            index_ = ""; channels = 0; default_ = 0; special = 0; rank = n + 1
            for (i = 1; i <= NF; i++) {
                eq = match($i, /=/); key = substr($i, 1, eq - 1); value = tolower(substr($i, eq + 1))
                if (key == "index") index_ = value
                else if (key == "channels") channels = value + 0
                else if (key == "disposition:default") default_ = value + 0
                else if ((key == "disposition:comment" || key == "disposition:visual_impaired") && value == 1) special = 1
                else if (key == "tag:title" && value ~ /commentary|descripti/) special = 1
                else if (key == "tag:language") for (l = n; l >= 1; l--) if (wanted[l] == value) rank = l
            }
            score = special * 1000000 + rank * 10000 + (1 - default_) * 1000 - channels
            if (best == "" || score < best_score) { best = index_; best_score = score }
        }
        END { print best }'
}

# Prints the indexes of up to 3 English text subtitle tracks, best first: plain subtitles before those for the hard of
# hearing, then in file order. Leaves out commentary and tracks that only cover signs or foreign dialogue. Image based
# subtitles (Blu-ray, DVD) can't be converted to text.
select_subtitles() {
    probe -select_streams s -of compact=p=0 \
        -show_entries stream=index,codec_name:stream_disposition=forced,comment,hearing_impaired:stream_tags=language,title \
        "$1" | awk -F'|' '
        /^index=/ {
            index_ = ""; text = 0; english = 0; skip = 0; sdh = 0
            for (i = 1; i <= NF; i++) {
                eq = match($i, /=/); key = substr($i, 1, eq - 1); value = tolower(substr($i, eq + 1))
                if (key == "index") index_ = value
                else if (key == "codec_name") text = value ~ /^(subrip|ass|ssa|mov_text|webvtt|text)$/
                else if (key == "tag:language") english = value ~ /^en(g|$|-)/
                else if ((key == "disposition:forced" || key == "disposition:comment") && value == 1) skip = 1
                else if (key == "disposition:hearing_impaired" && value == 1) sdh = 1
                else if (key == "tag:title" && value ~ /forced|foreign|sign|song|commentary/) skip = 1
                else if (key == "tag:title" && value ~ /sdh|hearing|(^|[^a-z])cc([^a-z]|$)/) sdh = 1
            }
            if (text && english && !skip) print sdh, index_
        }' | sort -n -k1,1 -k2,2 | head -n 3 | cut -d' ' -f2
}

# Best effort: without a usable track the app searches OpenSubtitles instead.
save_subtitles() {
    local tracks work track cues args=()
    mapfile -t tracks < <(select_subtitles "$input")
    if [ "${#tracks[@]}" -eq 0 ]; then
        echo "No English text subtitles in the original"
        return
    fi
    work="$("${as_owner[@]}" mktemp -d)" || return
    for track in "${tracks[@]}"; do
        args+=(-map "0:$track" -f webvtt "$work/$track.vtt")
    done
    timeout 1800 "${as_owner[@]}" ffmpeg -nostdin -nostats -v error -i "$input" "${args[@]}" \
        || echo "Reading the subtitles of the original failed"
    for track in "${tracks[@]}"; do
        # Fewer than one line a minute is an unmarked track for foreign dialogue only
        cues="$(grep -c -e '-->' "$work/$track.vtt" 2> /dev/null)"
        if awk -v c="${cues:-0}" -v s="$1" 'BEGIN { exit !(c > 0 && c >= s / 60) }'; then
            "${as_owner[@]}" cp "$work/$track.vtt" "$subtitles" && echo "Saved subtitle stream $track ($cues lines)"
            break
        fi
        echo "Not using subtitle stream $track: only ${cues:-0} lines"
    done
    rm -rf "$work"
}

duration() { probe -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 "$1"; }
count_streams() { probe -select_streams "$2" -show_entries stream=index -of csv=p=0 "$1" | grep -c '[0-9]'; }

audio="$(select_audio "$input")" || fail "cannot read the audio tracks of $input"
audio_args=()
if [ -n "$audio" ]; then
    echo "Using audio stream $audio (preferred languages: $languages)"
    # loudnorm (EBU R128): I=-16 integrated loudness, TP=-1.5 true peak limit, LRA=7 loudness range.
    # It resamples to 192 kHz internally, so the output rate has to be set back to 48 kHz.
    audio_args=(-map "0:$audio" -c:a aac -b:a 192k -ac 2 -ar 48000 -af loudnorm=I=-16:TP=-1.5:LRA=7)
else
    echo "No audio stream found"
fi

# H.264 High Profile Level 4.1 works on all Chromecasts. 0:V:0 = first video stream that is not cover art.
"${as_owner[@]}" ffmpeg -nostdin -nostats -stats_period 30 -progress pipe:1 \
    -i "$input" \
    -map 0:V:0 -c:v libx264 -profile:v high -level:v 4.1 -pix_fmt yuv420p -crf 18 -preset medium \
    "${audio_args[@]}" \
    -movflags +faststart -f mp4 -y "$output" || fail "ffmpeg exited with $?"

# --- Checks ---
[ "$(count_streams "$output" V)" -ge 1 ] || reject "output has no video"
[ -z "$audio" ] || [ "$(count_streams "$output" a)" -ge 1 ] || reject "output has no audio"

input_seconds="$(duration "$input")"
output_seconds="$(duration "$output")"
[[ "$output_seconds" =~ ^[0-9.]+$ ]] || reject "output has no duration"
if [[ "$input_seconds" =~ ^[0-9.]+$ ]]; then
    # A broken or half-copied input makes ffmpeg stop early without an error. Allow 2% (at least 5 s), because
    # containers often count a subtitle or audio track that runs slightly longer than the video.
    awk -v i="$input_seconds" -v o="$output_seconds" 'BEGIN { t = i * 0.02; if (t < 5) t = 5; exit !(o >= i - t) }' \
        || reject "output is ${output_seconds}s long, input is ${input_seconds}s"
fi
echo "Conversion checked: ${output_seconds}s of ${input_seconds}s"

save_subtitles "$output_seconds"
exit 0
