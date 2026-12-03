package vn.rikkei.jobmatch.application;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record UpdateApplicationStatusRequest(
        @NotBlank(message = "status là bắt buộc")
        @Pattern(regexp = "SUBMITTED|REVIEWING|REJECTED|HIRED",
                message = "Trạng thái hồ sơ không hợp lệ")
        String status) {
}
