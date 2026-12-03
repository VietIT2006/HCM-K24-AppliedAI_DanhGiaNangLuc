package vn.rikkei.jobmatch.application;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.jobmatch.common.BusinessException;
import vn.rikkei.jobmatch.common.BadRequestException;
import vn.rikkei.jobmatch.common.ResourceNotFoundException;
import vn.rikkei.jobmatch.job.Job;
import vn.rikkei.jobmatch.job.LevelCount;
import vn.rikkei.jobmatch.job.JobRepository;

@Service
@Transactional
public class ApplicationService {

    private final ApplicationRepository applicationRepository;
    private final JobRepository jobRepository;

    public ApplicationService(ApplicationRepository applicationRepository, JobRepository jobRepository) {
        this.applicationRepository = applicationRepository;
        this.jobRepository = jobRepository;
    }

    public ApplicationResponse apply(Long jobId, ApplyRequest req) {
        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tin tuyển dụng id=" + jobId));
        if (!"OPEN".equals(job.getStatus())) {
            throw new BusinessException(HttpStatus.CONFLICT, "JOB_CLOSED", "Tin tuyển dụng đã đóng");
        }
        String email = req.candidateEmail().trim().toLowerCase();
        if (applicationRepository.existsByJobIdAndCandidateEmailIgnoreCase(jobId, email)) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_APPLIED", "Ứng viên đã nộp hồ sơ cho tin này");
        }
        JobApplication a = new JobApplication();
        a.setJob(job);
        a.setCandidateEmail(email);
        a.setStatus("SUBMITTED");
        a.setAppliedAt(LocalDateTime.now().withNano(0));
        return ApplicationResponse.from(applicationRepository.save(a));
    }

    public ApplicationResponse updateStatus(Long applicationId, UpdateApplicationStatusRequest request) {
        JobApplication application = applicationRepository.findById(applicationId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy hồ sơ ứng tuyển id=" + applicationId));
        String current = application.getStatus();
        String next = request.status();
        boolean allowed = switch (current) {
            case "SUBMITTED" -> Set.of("REVIEWING", "REJECTED").contains(next);
            case "REVIEWING" -> Set.of("REJECTED", "HIRED").contains(next);
            default -> false;
        };
        if (!allowed) {
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_TRANSITION",
                    "Không thể chuyển trạng thái từ " + current + " sang " + next);
        }
        application.setStatus(next);
        if ("HIRED".equals(next)) {
            application.getJob().setStatus("CLOSED");
        }
        return ApplicationResponse.from(application);
    }

    @Transactional(readOnly = true)
    public List<ApplicationResponse> getForJob(Long jobId, String status) {
        jobRepository.findById(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tin tuyển dụng id=" + jobId));
        if (status != null && !Set.of("SUBMITTED", "REVIEWING", "REJECTED", "HIRED").contains(status)) {
            throw new BadRequestException("Trạng thái hồ sơ không hợp lệ");
        }
        return applicationRepository.findByJobIdOrderByAppliedAtAscIdAsc(jobId).stream()
                .filter(application -> status == null || status.equals(application.getStatus()))
                .map(ApplicationResponse::from)
                .toList();
    }

    public List<JobLevelStats> statistics() {
        var openByLevel = jobRepository.countOpenJobsByLevel().stream()
                .collect(Collectors.toMap(LevelCount::level, LevelCount::count));
        var applicationsByLevel = applicationRepository.countApplicationsByJobLevel().stream()
                .collect(Collectors.toMap(LevelCount::level, LevelCount::count));
        return List.of("INTERN", "FRESHER", "JUNIOR", "MIDDLE").stream()
                .map(level -> new JobLevelStats(level, openByLevel.getOrDefault(level, 0L),
                        applicationsByLevel.getOrDefault(level, 0L)))
                .toList();
    }
}
