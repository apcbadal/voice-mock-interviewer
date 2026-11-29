package com.apcbadal.interviewer.repo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import com.apcbadal.interviewer.domain.StackItem;

public interface StackItemRepository extends JpaRepository<StackItem, Long> {

    List<StackItem> findByChatIdOrderByTierAscIdAsc(Long chatId);

    List<StackItem> findByChatIdAndCategory(Long chatId, String category);

    Optional<StackItem> findByChatIdAndTopic(Long chatId, String topic);

    @Transactional
    void deleteByChatId(Long chatId);
}
