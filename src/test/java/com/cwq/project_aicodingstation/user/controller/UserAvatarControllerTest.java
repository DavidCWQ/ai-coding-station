package com.cwq.project_aicodingstation.user.controller;

import com.cwq.project_aicodingstation.user.avatar.UserAvatarService;
import com.cwq.project_aicodingstation.user.avatar.UserAvatarStore;
import com.cwq.project_aicodingstation.user.service.SysUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserAvatarControllerTest {

    @TempDir
    Path directory;

    private MockMvc mockMvc;
    private byte[] png;

    @BeforeEach
    void setUp() throws Exception {
        png = pngBytes();
        UserAvatarStore store = new UserAvatarStore(directory, uri -> png);
        store.storeBytes(15L, png);
        UserAvatarController controller = new UserAvatarController();
        ReflectionTestUtils.setField(controller, "store", store);
        ReflectionTestUtils.setField(controller, "avatarService", mock(UserAvatarService.class));
        ReflectionTestUtils.setField(controller, "sysUserService", mock(SysUserService.class));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void serve_returnsStoredAvatar() throws Exception {
        mockMvc.perform(get("/avatars/15.png"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(png));
    }

    @Test
    void serve_returnsNotFoundForUnknownFile() throws Exception {
        mockMvc.perform(get("/avatars/99.png"))
                .andExpect(status().isNotFound());
    }

    private static byte[] pngBytes() throws Exception {
        BufferedImage image = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }
}
