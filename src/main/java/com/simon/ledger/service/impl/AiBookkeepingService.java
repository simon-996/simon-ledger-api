package com.simon.ledger.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.dto.req.AiParseReq;
import com.simon.ledger.dto.resp.AiCapabilityResp;
import com.simon.ledger.dto.resp.AiDraftResp;
import com.simon.ledger.entity.LedgerPerson;
import com.simon.ledger.infrastructure.ai.AiProviderConfig;
import com.simon.ledger.infrastructure.ai.AiCategoryContext;
import com.simon.ledger.infrastructure.ai.DeepSeekDraftClient;
import com.simon.ledger.infrastructure.ai.TencentOcrClient;
import com.simon.ledger.mapper.LedgerPersonMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class AiBookkeepingService {
    public static final int MAX_IMAGE_BYTES = 3_000_000;
    private final AiBookkeepingAccess access;
    private final AiUsageLimiter limiter;
    private final DeepSeekDraftClient provider;
    private final TencentOcrClient ocr;
    private final LedgerPersonMapper people;
    private final AiDraftValidator validator;
    private final AiParsingContextFactory contextFactory;
    private final AiSemanticDraftValidator semanticValidator;
    private final AiProviderConfig config;

    public AiCapabilityResp capability(String ledgerUuid) {
        if (limiter.killSwitchEnabled()) {
            return new AiCapabilityResp(false, false, false, "AI 记账临时维护中");
        }
        final AiBookkeepingAccess.Context context;
        try {
            context = access.requireAllowed(ledgerUuid);
        } catch (BusinessException exception) {
            return new AiCapabilityResp(false, false, false, "未授权或没有账本记账权限");
        }
        boolean text = config.textAvailable();
        boolean voice = text && config.voiceAvailable();
        boolean image = text && config.imageAvailable();
        AiUsageLimiter.Limits limits = limiter.remaining(context.user().getId());
        return new AiCapabilityResp(text, voice, image, text ? null : "AI 服务尚未配置", 2,
                text ? limits.parseRemaining() : 0,
                voice ? limits.transcribeRemaining() : 0,
                image ? limits.imageRemaining() : 0,
                limits.dailyLimit(), limits.imageDailyLimit());
    }

    public AiDraftResp parse(String ledgerUuid, AiParseReq request) {
        AiBookkeepingAccess.Context context = access.requireAllowed(ledgerUuid);
        if (!config.textAvailable()) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "AI 文字记账未配置");
        }
        if (request.getText() == null || request.getText().isBlank()
                || request.getText().codePointCount(0, request.getText().length()) > 1000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "描述须在 1 到 1000 字之间");
        }
        final ZoneId zone;
        try {
            zone = ZoneId.of(request.getZone());
        } catch (DateTimeException | NullPointerException exception) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "时区无效");
        }
        int schemaVersion = request.getSchemaVersion() == null ? 1 : request.getSchemaVersion();
        if (schemaVersion != 1 && schemaVersion != 2) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的 AI 草稿版本");
        }
        var activePeople = AiPersonMatcher.activePeople(context.ledger().getId(),
                people.selectList(Wrappers.<LedgerPerson>lambdaQuery()
                        .eq(LedgerPerson::getLedgerId, context.ledger().getId())
                        .isNull(LedgerPerson::getDeletedAt)));
        if (schemaVersion == 1) {
            AiCategoryContext categories = new AiCategoryContext(request.getExpenseCategories(), request.getIncomeCategories());
            try (var permit = limiter.acquire(context.user().getId())) {
                limiter.consume("parse", context.user().getId());
                try {
                    String result = provider.parse(request.getText(), zone, context.ledger().getBaseCurrencyCode(), categories,
                            activePeople.stream().map(LedgerPerson::getName).toList());
                    return validator.validate(result, context.ledger(), context.user().getId(), zone,
                            activePeople, categories);
                } catch (RuntimeException exception) {
                    limiter.refund("parse", context.user().getId());
                    throw exception;
                }
            }
        }
        var parsingContext = contextFactory.create(context.ledger(), context.user().getId(), zone, request, activePeople);
        try (var permit = limiter.acquire(context.user().getId())) {
            limiter.consume("parse", context.user().getId());
            try {
                return semanticValidator.validate(provider.parse(parsingContext), parsingContext);
            } catch (RuntimeException exception) {
                limiter.refund("parse", context.user().getId());
                throw exception;
            }
        }
    }

    /**
     * Receipt OCR uses a separate daily quota. The image is only passed through
     * memory; OCR output, not the image, reaches the existing semantic pipeline.
     */
    public AiDraftResp parseImage(String ledgerUuid, InputStream stream, long contentLength,
                                  String contentType, String zone, List<String> expenseCategories,
                                  List<String> incomeCategories) {
        return parseImage(ledgerUuid, stream, contentLength, contentType, zone,
                expenseCategories, incomeCategories, false);
    }

    public AiDraftResp parseImage(String ledgerUuid, InputStream stream, long contentLength,
                                  String contentType, String zone, List<String> expenseCategories,
                                  List<String> incomeCategories, boolean minorityLanguages) {
        AiBookkeepingAccess.Context context = access.requireAllowed(ledgerUuid);
        if (!config.imageAvailable()) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "小票识别尚未配置");
        }
        if (contentLength > MAX_IMAGE_BYTES) throw tooLarge();
        final ZoneId zoneId;
        try {
            zoneId = ZoneId.of(zone);
        } catch (DateTimeException | NullPointerException exception) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "时区无效");
        }
        if (!supportedImageType(contentType)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "仅支持 JPG 或 PNG 图片");
        }
        byte[] image;
        try {
            image = stream.readNBytes(MAX_IMAGE_BYTES + 1);
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "图片读取失败");
        }
        if (image.length > MAX_IMAGE_BYTES) throw tooLarge();
        validateImage(image);
        var activePeople = AiPersonMatcher.activePeople(context.ledger().getId(),
                people.selectList(Wrappers.<LedgerPerson>lambdaQuery()
                        .eq(LedgerPerson::getLedgerId, context.ledger().getId())
                        .isNull(LedgerPerson::getDeletedAt)));
        AiParseReq request = new AiParseReq();
        request.setZone(zoneId.toString());
        request.setSchemaVersion(2);
        request.setExpenseCategories(expenseCategories);
        request.setIncomeCategories(incomeCategories);
        try (var permit = limiter.acquire(context.user().getId())) {
            request.setText(ocr.extract(image, minorityLanguages));
            var parsingContext = contextFactory.create(context.ledger(), context.user().getId(), zoneId,
                    request, activePeople);
            limiter.consume("image", context.user().getId());
            try {
                return semanticValidator.validate(provider.parse(parsingContext), parsingContext);
            } catch (RuntimeException exception) {
                limiter.refund("image", context.user().getId());
                throw exception;
            }
        }
    }

    private boolean supportedImageType(String contentType) {
        if (contentType == null || contentType.isBlank()) return true;
        String type = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return "image/jpeg".equals(type) || "image/jpg".equals(type)
                || "image/png".equals(type) || "application/octet-stream".equals(type);
    }

    private void validateImage(byte[] image) {
        if (image == null || image.length < 8) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "图片为空或格式无效");
        }
        boolean jpeg = (image[0] & 0xFF) == 0xFF && (image[1] & 0xFF) == 0xD8
                && (image[2] & 0xFF) == 0xFF;
        boolean png = (image[0] & 0xFF) == 0x89 && image[1] == 'P' && image[2] == 'N'
                && image[3] == 'G' && image[4] == 0x0D && image[5] == 0x0A
                && image[6] == 0x1A && image[7] == 0x0A;
        if (!jpeg && !png) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "图片为空或格式无效");
        }
    }

    private BusinessException tooLarge() {
        return new BusinessException(ErrorCode.PAYLOAD_TOO_LARGE, "图片不能超过 3 MB");
    }
}
