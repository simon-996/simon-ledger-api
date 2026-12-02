package com.simon.ledger.infrastructure.ai;

import com.simon.ledger.common.exception.BusinessException;
import com.tencentcloudapi.common.exception.TencentCloudSDKException;
import com.tencentcloudapi.ocr.v20181119.OcrClient;
import com.tencentcloudapi.ocr.v20181119.models.GeneralAccurateOCRRequest;
import com.tencentcloudapi.ocr.v20181119.models.GeneralAccurateOCRResponse;
import com.tencentcloudapi.ocr.v20181119.models.TextDetection;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

class TencentOcrClientTests {
    private static final byte[] IMAGE = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF,
            (byte) 0xE0, 0, 0x10, 'J', 'F'};

    @Test
    void combinesDetectedLinesIntoPlainText() {
        var detection = mock(TextDetection.class);
        when(detection.getDetectedText()).thenReturn("便利店");
        var response = mock(GeneralAccurateOCRResponse.class);
        when(response.getTextDetections()).thenReturn(new TextDetection[]{detection});
        try (MockedConstruction<OcrClient> ignored = mockConstruction(OcrClient.class,
                (client, context) -> when(client.GeneralAccurateOCR(any(GeneralAccurateOCRRequest.class)))
                        .thenReturn(response))) {
            assertEquals("便利店", new TencentOcrClient(imageConfig()).extract(IMAGE));
        }
    }

    @Test
    void defaultModeDoesNotEnableMultiLanguageOcr() {
        var detection = mock(TextDetection.class);
        when(detection.getDetectedText()).thenReturn("便利店");
        var response = mock(GeneralAccurateOCRResponse.class);
        when(response.getTextDetections()).thenReturn(new TextDetection[]{detection});
        AtomicReference<GeneralAccurateOCRRequest> captured = new AtomicReference<>();
        try (MockedConstruction<OcrClient> ignored = mockConstruction(OcrClient.class,
                (client, context) -> when(client.GeneralAccurateOCR(any(GeneralAccurateOCRRequest.class)))
                        .thenAnswer(invocation -> {
                            captured.set(invocation.getArgument(0));
                            return response;
                        }))) {
            new TencentOcrClient(imageConfig()).extract(IMAGE);
        }
        assertNull(captured.get().getConfigID());
    }

    @Test
    void minorityLanguageModeEnablesMultiLanguageOcr() {
        var detection = mock(TextDetection.class);
        when(detection.getDetectedText()).thenReturn("ข้าวผัดกุ้ง");
        var response = mock(GeneralAccurateOCRResponse.class);
        when(response.getTextDetections()).thenReturn(new TextDetection[]{detection});
        AtomicReference<GeneralAccurateOCRRequest> captured = new AtomicReference<>();
        try (MockedConstruction<OcrClient> ignored = mockConstruction(OcrClient.class,
                (client, context) -> when(client.GeneralAccurateOCR(any(GeneralAccurateOCRRequest.class)))
                        .thenAnswer(invocation -> {
                            captured.set(invocation.getArgument(0));
                            return response;
                        }))) {
            new TencentOcrClient(imageConfig()).extract(IMAGE, true);
        }
        assertEquals("MulOCR", captured.get().getConfigID());
    }

    @Test
    void emptyOcrResultIsRejectedAsBadRequest() {
        var response = mock(GeneralAccurateOCRResponse.class);
        when(response.getTextDetections()).thenReturn(new TextDetection[0]);
        try (MockedConstruction<OcrClient> ignored = mockConstruction(OcrClient.class,
                (client, context) -> when(client.GeneralAccurateOCR(any(GeneralAccurateOCRRequest.class)))
                        .thenReturn(response))) {
            var exception = assertThrows(BusinessException.class,
                    () -> new TencentOcrClient(imageConfig()).extract(IMAGE));
            assertEquals(com.simon.ledger.common.ErrorCode.BAD_REQUEST, exception.getErrorCode());
            assertTrue(exception.getMessage().contains("未识别到账单文字"));
        }
    }

    @Test
    void providerFailureLogsOnlySafeTencentFieldsAndNeverTheImage() {
        TencentCloudSDKException sdkException = new TencentCloudSDKException(
                "private provider detail", "tencent-request-ocr-123", "AuthFailure.InvalidSecretId");
        List<String> messages = new ArrayList<>();
        var appender = new AbstractAppender("tencent-ocr-privacy-test", null,
                PatternLayout.createDefaultLayout(), false, null) {
            @Override public void append(LogEvent event) { messages.add(event.getMessage().getFormattedMessage()); }
        };
        Logger logger = (Logger) LogManager.getLogger(TencentOcrClient.class);
        var previousLevel = logger.getLevel();
        var previousAdditive = logger.isAdditive();
        logger.setAdditive(false);
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.ALL);
        try (MockedConstruction<OcrClient> ignored = mockConstruction(OcrClient.class,
                (client, context) -> when(client.GeneralAccurateOCR(any(GeneralAccurateOCRRequest.class)))
                        .thenThrow(sdkException))) {
            BusinessException exception = assertThrows(BusinessException.class,
                    () -> new TencentOcrClient(imageConfig()).extract(IMAGE));
            assertTrue(exception.getMessage().contains("小票识别暂不可用"));
            String logs = String.join("\n", messages);
            assertTrue(logs.contains("errorCode=AuthFailure.InvalidSecretId"));
            assertTrue(logs.contains("requestId=tencent-request-ocr-123"));
            assertFalse(logs.contains("private provider detail"));
            assertFalse(logs.contains("ocr-id"));
            assertFalse(logs.contains("ocr-key"));
            assertFalse(logs.contains(java.util.Base64.getEncoder().encodeToString(IMAGE)));
        } finally {
            logger.removeAppender(appender);
            logger.setAdditive(previousAdditive);
            logger.setLevel(previousLevel);
            appender.stop();
        }
    }

    private AiProviderConfig imageConfig() {
        return new AiProviderConfig("deepseek-test-key", "deepseek-flash", "", "",
                "ocr-id", "ocr-key");
    }
}
