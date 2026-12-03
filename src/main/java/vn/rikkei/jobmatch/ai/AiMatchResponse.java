package vn.rikkei.jobmatch.ai;

import java.util.List;

public record AiMatchResponse(List<String> skills, String level, List<Match> matches, String model) {
    public record Match(Long jobId, String title, String company, int score, String reason) {
    }
}
