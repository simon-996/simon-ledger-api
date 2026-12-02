package com.simon.ledger.infrastructure.ai;

import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import com.tencentcloudapi.common.Credential;
import com.tencentcloudapi.common.exception.TencentCloudSDKException;
import com.tencentcloudapi.common.profile.ClientProfile;
import com.tencentcloudapi.common.profile.HttpProfile;
import com.tencentcloudapi.ocr.v20181119.OcrClient;
import com.tencentcloudapi.ocr.v20181119.models.GeneralAccurateOCRRequest;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Base64;

@Component
@RequiredArgsConstructor
public class TencentOcrClient {
    private static final Logger log = LoggerFactory.getLogger(TencentOcrClient.class);
    private static final int MAX_TEXT_CHARS = 4000;
    private final AiProviderConfig config;

    /**
     * Extracts plain text from an image. The image stays in memory only and is
     * never written to disk, object storage, or application logs.
     */
    public String extract(byte[] image) {
        return extract(image, false);
    }

    /**
     * @param minorityLanguages enables Tencent's 100+ language MulOCR mode.
     *        It is noticeably slower than the default Chinese/English recognizer,
     *        so callers opt in only for receipts in other languages.
     */
    public String extract(byte[] image, boolean minorityLanguages) {
        if (!config.imageAvailable()) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "小票识别尚未配置");
        }
        try {
            HttpProfile httpProfile = new HttpProfile();
            httpProfile.setConnTimeout(5);
            httpProfile.setReadTimeout(25);
            ClientProfile profile = new ClientProfile();
            profile.setHttpProfile(httpProfile);
            OcrClient client = new OcrClient(new Credential(
                    config.tencentOcrSecretId(), config.tencentOcrSecretKey()), "ap-shanghai", profile);
            GeneralAccurateOCRRequest request = new GeneralAccurateOCRRequest();
            request.setImageBase64(Base64.getEncoder().encodeToString(image));
            if (minorityLanguages) {
                request.setConfigID("MulOCR");
            }
            var response = client.GeneralAccurateOCR(request);
            if (response == null || response.getTextDetections() == null
                    || response.getTextDetections().length == 0) {
                throw empty();
            }
            StringBuilder text = new StringBuilder();
            for (var detection : response.getTextDetections()) {
                String line = detection == null ? null : detection.getDetectedText();
                if (line == null || line.isBlank()) continue;
                if (!text.isEmpty()) text.append('\n');
                text.append(line.trim());
                if (text.length() >= MAX_TEXT_CHARS) break;
            }
            if (text.isEmpty()) throw empty();
            return text.length() <= MAX_TEXT_CHARS
                    ? text.toString() : text.substring(0, MAX_TEXT_CHARS);
        } catch (BusinessException exception) {
            throw exception;
        } catch (TencentCloudSDKException exception) {
            log.warn("Tencent OCR request failed errorCode={} requestId={} exceptionType={}",
                    AiDiagnosticLog.safeIdentifier(exception.getErrorCode()),
                    AiDiagnosticLog.safeIdentifier(exception.getRequestId()),
                    exception.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private BusinessException empty() {
        return new BusinessException(ErrorCode.BAD_REQUEST, "未识别到账单文字，请换一张更清晰的图片");
    }

    private BusinessException unavailable() {
        return new BusinessException(ErrorCode.SYSTEM_ERROR, "小票识别暂不可用，请稍后重试");
    }
}
