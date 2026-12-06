package com.animeapi.repository;

import com.animeapi.model.SubtitleTrack;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface SubtitleTrackRepository extends JpaRepository<SubtitleTrack, Long> {

    List<SubtitleTrack> findByEpisodeIdOrderByIdAsc(Long episodeId);
}
