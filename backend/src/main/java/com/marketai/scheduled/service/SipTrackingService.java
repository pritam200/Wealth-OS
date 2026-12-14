package com.marketai.scheduled.service;

import com.marketai.scheduled.dto.InstallmentStatus;
import com.marketai.scheduled.entity.RecurringInvestment;
import com.marketai.scheduled.entity.SipInstallment;
import com.marketai.scheduled.entity.SipMandate;
import com.marketai.scheduled.entity.SipSchedule;
import com.marketai.scheduled.repository.SipInstallmentRepository;
import com.marketai.scheduled.repository.SipMandateRepository;
import com.marketai.scheduled.repository.SipScheduleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Synchronises the separated {@link SipMandate}, {@link SipSchedule}, and {@link SipInstallment}
 * persistence tables with {@link RecurringInvestment} changes and transaction reconciliation.
 */
@Service
@RequiredArgsConstructor
public class SipTrackingService {

    private final SipMandateRepository mandateRepo;
    private final SipScheduleRepository scheduleRepo;
    private final SipInstallmentRepository installmentRepo;

    @Transactional
    public SipSchedule syncFromRecurring(RecurringInvestment ri, List<InstallmentStatus> statuses, LocalDate nextInstallmentDate) {
        if (ri == null || ri.getId() == null || ri.getUser() == null) return null;
        Long userId = ri.getUser().getId();

        Long mandateId = null;
        if (ri.getMandateRef() != null && !ri.getMandateRef().isBlank()) {
            SipMandate mandate = mandateRepo.findByUserIdAndUmrn(userId, ri.getMandateRef().trim())
                .orElseGet(() -> mandateRepo.save(SipMandate.builder()
                    .userId(userId)
                    .bankAccountId(ri.getSourceAccountId())
                    .umrn(ri.getMandateRef().trim())
                    .maxAmount(ri.getAmount())
                    .startDate(ri.getStartDate())
                    .status("ACTIVE")
                    .build()));
            mandateId = mandate.getId();
        }

        SipSchedule schedule = scheduleRepo.findByRecurringInvestmentId(ri.getId())
            .orElseGet(SipSchedule::new);
        schedule.setUserId(userId);
        schedule.setRecurringInvestmentId(ri.getId());
        schedule.setMandateId(mandateId);
        schedule.setSymbol(ri.getLinkedSymbol());
        schedule.setLabel(ri.getLabel());
        schedule.setFrequency(ri.getFrequency() != null ? ri.getFrequency() : RecurringInvestment.Frequency.MONTHLY);
        schedule.setDueDay(ri.getStartDate() != null ? ri.getStartDate().getDayOfMonth() : null);
        schedule.setAmount(ri.getAmount());
        schedule.setStartDate(ri.getStartDate());
        schedule.setEndDate(ri.getTenureMonths() != null && ri.getStartDate() != null
            ? ri.getStartDate().plusMonths(ri.getTenureMonths()) : null);
        schedule.setNextInstallmentDate(nextInstallmentDate);
        schedule.setStatus(ri.getStatus() != null ? ri.getStatus() : "ACTIVE");
        schedule.setUpdatedAt(LocalDateTime.now());
        SipSchedule saved = scheduleRepo.save(schedule);

        if (statuses != null) {
            installmentRepo.deleteByScheduleId(saved.getId());
            List<SipInstallment> rows = statuses.stream()
                .filter(s -> s.getDueDate() != null)
                .map(s -> SipInstallment.builder()
                    .userId(userId)
                    .scheduleId(saved.getId())
                    .dueDate(s.getDueDate())
                    .expectedAmount(s.getExpectedAmount() != null ? s.getExpectedAmount() : ri.getAmount())
                    .actualAmount(s.getActualAmount())
                    .status(mapStatus(s.getStatus()))
                    .executedDate("COMPLETED".equals(s.getStatus()) || "PARTIAL".equals(s.getStatus()) ? s.getDueDate() : null)
                    .note(s.getNote())
                    .updatedAt(LocalDateTime.now())
                    .build())
                .toList();
            if (!rows.isEmpty()) installmentRepo.saveAll(rows);
        }
        return saved;
    }

    @Transactional
    public void removeForRecurring(Long recurringInvestmentId) {
        scheduleRepo.findByRecurringInvestmentId(recurringInvestmentId).ifPresent(s -> {
            installmentRepo.deleteByScheduleId(s.getId());
            scheduleRepo.deleteById(s.getId());
        });
    }

    public List<SipMandate> listMandates(Long userId) {
        return mandateRepo.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional
    public SipMandate createMandate(Long userId, Long bankAccountId, String bankName, String umrn,
                                    BigDecimal maxAmount, LocalDate startDate, LocalDate endDate) {
        return mandateRepo.save(SipMandate.builder()
            .userId(userId)
            .bankAccountId(bankAccountId)
            .bankName(bankName)
            .umrn(umrn)
            .maxAmount(maxAmount)
            .startDate(startDate != null ? startDate : LocalDate.now())
            .endDate(endDate)
            .status("ACTIVE")
            .build());
    }

    public List<SipSchedule> listSchedules(Long userId) {
        return scheduleRepo.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public List<SipInstallment> listInstallments(Long userId, Long scheduleId) {
        SipSchedule schedule = scheduleRepo.findById(scheduleId)
            .filter(s -> s.getUserId().equals(userId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Schedule not found"));
        return installmentRepo.findByScheduleIdOrderByDueDateAsc(schedule.getId());
    }

    static SipInstallment.Status mapStatus(String status) {
        if (status == null) return SipInstallment.Status.UPCOMING;
        return switch (status) {
            case "COMPLETED", "EXECUTED" -> SipInstallment.Status.EXECUTED;
            case "PARTIAL" -> SipInstallment.Status.PARTIAL;
            case "FAILED" -> SipInstallment.Status.FAILED;
            case "MISSED" -> SipInstallment.Status.MISSED;
            case "PAUSED" -> SipInstallment.Status.PAUSED;
            default -> SipInstallment.Status.UPCOMING;
        };
    }
}
