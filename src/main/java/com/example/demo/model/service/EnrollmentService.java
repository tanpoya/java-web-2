package com.example.demo.model.service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet; // [13주차 연습문제] 잠그는 순서 : 번호 순으로 정렬되는 Set
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import com.example.demo.model.domain.Enrollment;
import com.example.demo.model.domain.Member;
import com.example.demo.model.domain.Post;
import com.example.demo.model.dto.SeatMessage;
import com.example.demo.model.repository.EnrollmentRepository;
import com.example.demo.model.repository.MemberRepository;
import com.example.demo.model.repository.PostRepository;
import com.example.demo.model.dto.Notification;

import org.springframework.transaction.annotation.Transactional;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

@Service // [11주차] 단계 4 : 신청 서비스
public class EnrollmentService {
    @Autowired
    private EnrollmentRepository enrollmentRepository;
    @Autowired
    private PostRepository postRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired // [12주차] 실시간 메시지
    // private SimpMessagingTemplate messagingTemplate;
    private ApplicationEventPublisher eventPublisher; // [12주차] 단계 3 : 이벤트 발행 (보내기는 커밋 뒤에 RealtimeNotifier 가)

    // 내 신청 내역
    public List<Enrollment> findMine(String username) {
        return enrollmentRepository.findByMember_UsernameOrderByIdDesc(username);
    }

    @Transactional // 단계 5 : 하나라도 실패하면 모두 취소 (롤백)
    // 단계 4 : 바구니의 모집글을 한 번에 신청 확정
    public int confirm(String username, Collection<Long> postIds) {
        if (postIds.isEmpty()) {
            throw new IllegalStateException("바구니가 비어 있습니다.");
        }
        Member member = memberRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("회원이 존재하지 않습니다."));
        // for (Long postId : postIds) {
        // [13주차 연습문제] 잠그는 순서 : 모집글 번호를 작은 것부터 정렬(TreeSet)한 뒤 그 순서로 잠근다
        // - 받은 순서 그대로 잠그면 A 는 F → G, B 는 G → F 로 잠가서 서로의 잠금을 기다리다 교착 상태(500)가 된다
        // - 모두 같은 순서(번호 순)로 잠그면 늦게 온 사람은 첫 번째 잠금에서 줄만 서고, 교착이 생기지 않는다
        // - TreeSet 은 같은 번호가 두 번 와도(F,F) 하나로 합친다
        Collection<Long> lockOrder = new TreeSet<>(postIds);
        for (Long postId : lockOrder) {
            // Post post = postRepository.findById(postId)
            Post post = postRepository.findByIdForUpdate(postId) // [13주차] 단계 3 : 잠그고 읽는다 (다른 신청은 줄 서서 기다린다)
                    .orElseThrow(() -> new IllegalStateException("삭제된 모집글이 바구니에 있습니다."));
            if (!post.isRecruit()) { // [13주차] 단계 1 : API 는 화면(담기 버튼)을 거치지 않는다 → 서버에서 다시 검사
                throw new IllegalStateException("모집글이 아닙니다 : " + post.getTitle());
            }
            if (enrollmentRepository.existsByMemberAndPost(member, post)) {
                throw new IllegalStateException("이미 신청한 모집글입니다 : " + post.getTitle());
            }
            if (post.isFull()) { // 담을 때는 자리가 있었지만, 그사이 마감됐을 수 있다
                throw new IllegalStateException("정원이 마감되었습니다 : " + post.getTitle());
            }
            Enrollment enrollment = new Enrollment();
            enrollment.setMember(member);
            enrollment.setPost(post);
            enrollment.setCreatedAt(LocalDateTime.now());
            try {
                enrollmentRepository.save(enrollment); // ① INSERT 신청 내역
            } catch (DataIntegrityViolationException e) { // [13주차] 단계 4 : UNIQUE 위반 = 같은 신청이 동시에 들어왔다
                throw new IllegalStateException("이미 신청한 모집글입니다 : " + post.getTitle());
            }

            post.setAppliedCount(post.getAppliedCount() + 1);
            postRepository.save(post); // ② UPDATE 신청 인원 + 1 (남은 자리 - 1)
            // messagingTemplate.convertAndSend("/topic/seats", SeatMessage.from(post)); //
            // [12주차] 단계 2 : 남은 자리를 바로 보낸다
            eventPublisher.publishEvent(SeatMessage.from(post)); // [12주차] 단계 3 : 이벤트만 던진다 (커밋되면 RealtimeNotifier 가 보낸다)
            String writer = post.getAuthor().getUsername();
            if (!writer.equals(username)) { // [12주차] 단계 4 : 모집글 쓴 사람에게 알림 (내 글에 내가 신청하면 생략)
                eventPublisher.publishEvent(new Notification(writer,
                        member.getName() + "님이 '" + post.getTitle() + "' 에 신청했습니다. ("
                                + post.getAppliedCount() + "/" + post.getCapacity() + ")",
                        post.getId()));
            }
        }
        // return postIds.size();
        return lockOrder.size(); // [13주차 연습문제] 같은 번호가 두 번 와도 실제로 신청한 개수만
    }

    // [11주차 연습문제 ①] 신청 취소 : 신청 내역 삭제 + 신청 인원 - 1 을 한 트랜잭션으로
    @Transactional // 두 작업 중 하나라도 실패하면 모두 롤백
    public void cancel(Long enrollmentId, String username) {
        Enrollment enrollment = enrollmentRepository.findById(enrollmentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "신청 내역이 존재하지 않습니다."));
        // 본인 신청만 취소 : 남의 신청 번호로 요청하면 403 (9주차 checkWriter 와 같은 방식)
        if (!enrollment.getMember().getUsername().equals(username)) {
            throw new AccessDeniedException("본인의 신청만 취소할 수 있습니다.");
        }
        Post post = enrollment.getPost(); // 트랜잭션 안에서 꺼낸 엔티티 → JPA 가 변경을 지켜본다
        post.setAppliedCount(Math.max(post.getAppliedCount() - 1, 0)); // save() 없음 : 커밋 때 변경 감지로 UPDATE
        enrollmentRepository.delete(enrollment); // DELETE 신청 내역

        // [12주차 연습문제 ①] 취소도 실시간 : cancel() 은 이미 @Transactional 이라 이벤트만 던지면 된다
        // → 커밋이 성공하면 RealtimeNotifier 가 보낸다 (롤백되면 보내지 않는다)
        eventPublisher.publishEvent(SeatMessage.from(post)); // 남은 자리가 다시 늘어난다 (마감 → 모집 중)
        String writer = post.getAuthor().getUsername();
        if (!writer.equals(username)) { // 모집글 쓴 사람에게 알림 (내 글의 신청을 내가 취소하면 생략)
            eventPublisher.publishEvent(new Notification(writer,
                    enrollment.getMember().getName() + "님이 '" + post.getTitle() + "' 신청을 취소했습니다. ("
                            + post.getAppliedCount() + "/" + post.getCapacity() + ")",
                    post.getId()));
        }
    }
}