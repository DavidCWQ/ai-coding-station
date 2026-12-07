package com.cwq.project_aicodingstation.mc.service;

import com.cwq.project_aicodingstation.mc.dto.McAllowlistUpdateRequest;
import com.cwq.project_aicodingstation.mc.dto.McGameruleUpdateRequest;
import com.cwq.project_aicodingstation.mc.dto.McOpResultVO;
import com.cwq.project_aicodingstation.mc.dto.McPermissionUpdateRequest;
import com.cwq.project_aicodingstation.mc.dto.McSettingsUpdateRequest;
import com.cwq.project_aicodingstation.mc.dto.McPackToggleRequest;
import com.cwq.project_aicodingstation.mc.dto.McWorldActivateRequest;
import com.cwq.project_aicodingstation.mc.vo.McConsoleVO;
import com.cwq.project_aicodingstation.mc.vo.McDownload;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.io.OutputStream;

public interface McBedrockService {

    McConsoleVO visitorConsole();

    McConsoleVO adminConsole();

    Resource worldIcon(String folder, boolean admin);

    /** 开流前校验世界存在，错误可仍以 JSON 返回。 */
    void ensureWorldDownloadable(String folder);

    /** 边压边写，供 HTTP 流式下载。 */
    void writeWorldZip(String folder, OutputStream out);

    Resource downloadBackup(String filename);

    McDownload downloadPack(String id);

    McOpResultVO updateSettings(McSettingsUpdateRequest req);

    McOpResultVO updateGamerules(McGameruleUpdateRequest req);

    McOpResultVO updatePermission(McPermissionUpdateRequest req);

    McOpResultVO updateAllowlist(McAllowlistUpdateRequest req);

    McOpResultVO activateWorld(McWorldActivateRequest req);

    McOpResultVO backupNow();

    McOpResultVO deleteWorld(String folder);

    McOpResultVO uploadWorld(MultipartFile file);

    McOpResultVO uploadPack(MultipartFile file);

    McOpResultVO setPackEnabled(McPackToggleRequest req);

    McOpResultVO deletePack(String id);

    Resource packIcon(String id, boolean admin);

    McOpResultVO deleteBackup(String filename);

    McOpResultVO startServer();

    McOpResultVO stopServer();

    McOpResultVO opStatus(String opId);
}
