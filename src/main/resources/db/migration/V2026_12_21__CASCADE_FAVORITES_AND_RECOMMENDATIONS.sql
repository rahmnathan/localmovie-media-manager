-- Deleting a title failed when it was someone's favorite or recommendation, which left it in the library without a file.
ALTER TABLE media_favorite DROP CONSTRAINT fk_media_favorite_media_file;
ALTER TABLE media_favorite ADD CONSTRAINT fk_media_favorite_media_file
    FOREIGN KEY (media_file_id) REFERENCES media_file(id) ON DELETE CASCADE;

ALTER TABLE media_recommendation DROP CONSTRAINT fk_media_recommendation_media_file;
ALTER TABLE media_recommendation ADD CONSTRAINT fk_media_recommendation_media_file
    FOREIGN KEY (media_file_id) REFERENCES media_file(id) ON DELETE CASCADE;
