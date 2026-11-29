package com.apcbadal.interviewer.repo;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.apcbadal.interviewer.domain.UserProfile;

public interface UserProfileRepository extends JpaRepository<UserProfile, Long> {

    List<UserProfile> findByActiveFalseAndInactiveSinceBefore(Instant before);
}
