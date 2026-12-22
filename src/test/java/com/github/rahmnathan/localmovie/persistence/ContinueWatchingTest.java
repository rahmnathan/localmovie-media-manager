package com.github.rahmnathan.localmovie.persistence;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import com.github.rahmnathan.localmovie.data.MediaFileDto;
import com.github.rahmnathan.localmovie.data.MediaPath;
import com.github.rahmnathan.localmovie.data.MediaRequest;
import com.github.rahmnathan.localmovie.media.event.MediaEventService;
import com.github.rahmnathan.localmovie.persistence.entity.MediaFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ContinueWatchingTest extends BaseIntegrationTest {
    private static final double LENGTH = 3000;

    @Autowired
    MediaPersistenceService persistenceService;
    @Autowired
    MediaViewService viewService;
    @Autowired
    MediaEventService eventService;
    @Autowired
    JdbcTemplate jdbc;

    private final String series = "Series/Show " + UUID.randomUUID();

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user-" + UUID.randomUUID(), null));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void nextEpisodeGoesByNumberAndIntoTheNextSeason() throws Exception {
        String one = add(series + "/Season 1/Episode 1.mp4");
        String two = add(series + "/Season 1/Episode 2.mkv");
        add(series + "/Season 1/Episode 2.mp4");
        String ten = add(series + "/Season 1/Episode 10.mp4");
        add(series + "/Season 2/Episode 10.mp4");
        String seasonTwo = add(series + "/Season 2/Episode 1.mp4");
        String seasonFour = add(series + "/Season 4/Episode 1.mp4");

        assertThat(next(one)).isEqualTo(two);
        assertThat(next(two)).isEqualTo(ten);
        assertThat(next(ten)).isEqualTo(seasonTwo);
        assertThat(persistenceService.getNextEpisode(seasonTwo).orElseThrow().getParent().getNumber()).isEqualTo(2);
        assertThat(persistenceService.getNextEpisode(seasonFour)).isEmpty();
        String lastOfSeasonTwo = next(seasonTwo);
        assertThat(persistenceService.getNextEpisode(lastOfSeasonTwo)).as("season 3 is missing").isEmpty();
        assertThat(persistenceService.getNextEpisode(add("Movies/Movie " + UUID.randomUUID() + ".mp4"))).isEmpty();
    }

    @Test
    void unfinishedTitlesStayAndFinishedMoviesGo() throws Exception {
        String unfinished = add("Movies/Unfinished " + UUID.randomUUID() + ".mp4");
        String finished = add("Movies/Finished " + UUID.randomUUID() + ".mp4");
        String episode = add(series + "/Season 1/Episode 1.mp4");
        add(series + "/Season 1/Episode 2.mp4");
        watch(unfinished, 1000);
        watch(finished, 2900);
        watch(episode, 1000);

        assertThat(continueWatching()).containsExactly(episode, unfinished);
        assertThat(persistenceService.countHistory()).isEqualTo(2);
    }

    @Test
    void finishedEpisodeOffersTheNextOneFromTheStart() throws Exception {
        String one = add(series + "/Season 1/Episode 1.mp4");
        String two = add(series + "/Season 1/Episode 2.mp4");
        String three = add(series + "/Season 2/Episode 1.mp4");
        watch(two, 2950); // seen before
        watch(one, 2950);

        List<MediaFileDto> media = persistenceService.getMediaFileDtos(request(0, 50));
        assertThat(media).extracting(MediaFileDto::getMediaFileId).containsExactly(two);
        assertThat(media.getFirst().getMediaViews()).isNullOrEmpty();

        watch(two, 2950);
        assertThat(continueWatching()).containsExactly(three);
        watch(three, 2950);
        assertThat(continueWatching()).isEmpty();
    }

    @Test
    void removedSeriesReturnsOnlyWhenWatchedAgain() throws Exception {
        String one = add(series + "/Season 1/Episode 1.mp4");
        String two = add(series + "/Season 1/Episode 2.mp4");
        String movie = add("Movies/Movie " + UUID.randomUUID() + ".mp4");
        watch(movie, 1000);
        watch(one, 2950);

        viewService.removeFromHistory(two); // the card shows the next episode, which has no view of its own
        assertThat(continueWatching()).containsExactly(movie);
        assertThat(persistenceService.getMediaFileDtoById(one).orElseThrow().getMediaViews()).as("progress is kept").hasSize(1);

        watch(one, 500);
        assertThat(continueWatching()).containsExactly(one, movie);
        viewService.removeFromHistory(movie);
        assertThat(continueWatching()).containsExactly(one);
    }

    @Test
    void pagesDoNotOverlap() throws Exception {
        for (int i = 0; i < 3; i++) {
            watch(add("Movies/Page " + UUID.randomUUID() + ".mp4"), 1000);
        }
        assertThat(persistenceService.getMediaFileDtos(request(0, 2))).hasSize(2);
        assertThat(persistenceService.getMediaFileDtos(request(1, 2))).hasSize(1);
    }

    private String add(String path) throws Exception {
        MediaPath mediaPath = MediaPath.parse("/home/test/LocalMedia/" + path);
        eventService.handleCreateEvent(mediaPath);
        return persistenceService.getMediaFileByPath(mediaPath).map(MediaFile::getMediaFileId).orElseThrow();
    }

    private void watch(String id, double position) {
        persistenceService.addView(id, position, LENGTH);
        // Watching the same position again changes nothing in the database, so set the time ourselves
        jdbc.update("UPDATE media_view SET updated = clock_timestamp()::timestamp WHERE media_file_id = (SELECT id FROM media_file WHERE media_file_id = ?)", id);
    }

    private String next(String id) {
        return persistenceService.getNextEpisode(id).orElseThrow().getMediaFileId();
    }

    private List<String> continueWatching() {
        return persistenceService.getMediaFileDtos(request(0, 50)).stream().map(MediaFileDto::getMediaFileId).toList();
    }

    private static MediaRequest request(int page, int pageSize) {
        return new MediaRequest(null, null, page, pageSize, null, null, null, "history");
    }
}
