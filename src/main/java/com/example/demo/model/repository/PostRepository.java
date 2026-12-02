package com.example.demo.model.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import com.example.demo.model.domain.Post;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import com.example.demo.model.domain.Member;

import java.util.Optional;

@Repository // 게시글 리포지토리 : save, findAll, findById, delete 는 이미 있다
public interface PostRepository extends JpaRepository<Post, Long> {

    // [여백 활용 ⑥] 모집 중인 글 : 정원이 있고(모집글) 아직 자리가 남은 글, 최신 순
    // Pageable 로 몇 개만 가져온다 (PageRequest.of(0, 5) → LIMIT 5)
    @Query("SELECT p FROM Post p WHERE p.capacity IS NOT NULL AND p.appliedCount < p.capacity ORDER BY p.id DESC")
    List<Post> findRecruiting(Pageable pageable);

    // [9주차 연습문제 ②] 작성자(author)의 username 으로 찾고, 번호 큰 순서(최신 글)로
    // → SELECT ... FROM posts p JOIN member m ... WHERE m.username = ? ORDER BY
    // p.id DESC
    List<Post> findByAuthor_UsernameOrderByIdDesc(String username);

    // [10주차] 단계 2 : 제목 또는 내용에 검색어가 들어간 글 (JPQL)
    @Query("SELECT p FROM Post p WHERE p.title LIKE %:keyword% OR p.content LIKE %:keyword%")
    Page<Post> search(@Param("keyword") String keyword, Pageable pageable);

    // [10주차 연습문제 ①] 내가 쓴 글 페이징 : 마지막에 Pageable 만 더하면 Page 가 된다
    // → 정렬(최신순)은 PageRequest 에 담아서 넘긴다 (LIMIT · OFFSET · count 는 스프링이 붙인다)
    Page<Post> findByAuthor_Username(String username, Pageable pageable);

    // [10주차 연습문제 ②] 작성자 이름에 검색어가 들어간 글 (글 → 작성자 → 이름 : posts JOIN member 자동)
    @Query("SELECT p FROM Post p WHERE p.author.name LIKE %:name%")
    Page<Post> searchByWriter(@Param("name") String name, Pageable pageable);

    boolean existsByAuthor(Member author); // 글 작성자가 존재하는지 (댓글 삭제 시 필요)

    // [13주차] 단계 3 : 비관적 잠금 = SELECT ... FOR UPDATE (먼저 잡은 트랜잭션이 끝날 때까지 다른 트랜잭션은
    // 기다린다)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Post p WHERE p.id = :id")
    Optional<Post> findByIdForUpdate(@Param("id") Long id);
}
