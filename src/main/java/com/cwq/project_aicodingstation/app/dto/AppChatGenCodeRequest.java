package com.cwq.project_aicodingstation.app.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

@Data
public class AppChatGenCodeRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull
    private Long appId;

    @NotNull
    private Long sessionId;

    @NotBlank
    @Size(max = 32000)
    private String message;

    private Integer protocolVersion;
    private String requestId;
    private Long baseMessageId;
    private Long retryOf;
    private JsonNode selectedElement;
    
    @Valid
    private AppReplaceImageRequest replaceImage;

    /** 缺省或 false 时关闭思考。只有显式 true 才开启。 */
    private Boolean reasoning;
}
