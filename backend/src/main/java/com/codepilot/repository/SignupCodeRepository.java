package com.codepilot.repository;

import com.codepilot.entity.SignupCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface SignupCodeRepository extends JpaRepository<SignupCode, String> {

    @Modifying
    @Query("delete from SignupCode s where s.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
