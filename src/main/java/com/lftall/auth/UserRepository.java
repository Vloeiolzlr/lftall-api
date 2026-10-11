package com.lftall.auth;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, UUID> {

	// email 컬럼이 citext 라 대소문자 상관없이 찾음
	Optional<User> findByEmail(String email);

	boolean existsByEmail(String email);

}
