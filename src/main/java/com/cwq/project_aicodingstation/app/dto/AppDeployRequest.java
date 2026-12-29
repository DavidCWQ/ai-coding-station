package com.cwq.project_aicodingstation.app.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 应用部署请求
 */
@Data
public class AppDeployRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull
    private Long appId;

    /** 准备和确认发布时必须明确指定同一个已校验版本。 */
    private Long messageId;

    /** 仅确认发布时必填，由 prepare 签发。 */
    private String confirmationId;
}
