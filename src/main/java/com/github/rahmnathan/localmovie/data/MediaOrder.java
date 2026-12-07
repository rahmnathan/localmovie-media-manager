package com.github.rahmnathan.localmovie.data;

import com.github.rahmnathan.localmovie.persistence.entity.QMediaFile;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.StringPath;
import lombok.Getter;

import java.util.HashMap;
import java.util.Map;

@Getter
public enum MediaOrder {
    DATE_ADDED("added", QMediaFile.mediaFile.created.desc()),
    RATING("rating", ratingDesc()),
    RELEASE_YEAR("year", QMediaFile.mediaFile.media.releaseYear.desc()),
    SEASONS_EPISODES("season-episode", QMediaFile.mediaFile.media.number.asc()),
    TITLE("title", QMediaFile.mediaFile.fileName.asc());

    private final String key;
    private final OrderSpecifier<?> orderSpecifier;

    private static final Map<String, MediaOrder> lookup = new HashMap<>();

    MediaOrder(String key, OrderSpecifier<?> orderSpecifier) {
        this.orderSpecifier = orderSpecifier;
        this.key = key;
    }

    static {
        for (MediaOrder mediaOrder : MediaOrder.values()) {
            lookup.put(mediaOrder.getKey(), mediaOrder);
        }
    }

    /*
     * imdbRating is a string. Unrated media is NULL (sorted first by Postgres in DESC) or "N/A" (sorts above
     * "9.x" because 'N' > '9'), so both would top the list. Map them to "", which sorts last in DESC.
     */
    private static OrderSpecifier<String> ratingDesc() {
        StringPath rating = QMediaFile.mediaFile.media.imdbRating;
        return new CaseBuilder()
                .when(rating.isNull().or(rating.eq("N/A"))).then("")
                .otherwise(rating)
                .desc();
    }

    public static MediaOrder lookup(String key) {
        return lookup.getOrDefault(key, MediaOrder.TITLE);
    }
}
