package vn.rikkei.jobmatch.application;

import java.util.List;

public record JobStatsResponse(List<JobLevelStats> byLevel) {
}
