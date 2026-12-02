package com.simon.ledger.service.impl;

import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.dto.resp.AiTranscriptionResp;
import com.simon.ledger.infrastructure.ai.AiProviderConfig;
import com.simon.ledger.infrastructure.ai.TencentSpeechClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class AiTranscriptionService {
    public static final int MAX_PCM_BYTES = 60 * 16000 * 2;
    public static final int MAX_AUDIO_BYTES = 4_000_000;
    private static final int MAX_BASE64_BYTES = 3_000_000;
    private final AiBookkeepingAccess access;
    private final AiUsageLimiter limiter;
    private final TencentSpeechClient speech;
    private final AiProviderConfig config;

    public enum AudioFormat {
        PCM("pcm"), M4A("m4a"), AAC("aac"), OGG_OPUS("ogg-opus"), MP3("mp3");

        private final String providerFormat;

        AudioFormat(String providerFormat) {
            this.providerFormat = providerFormat;
        }
    }

    public AiTranscriptionResp transcribe(String ledgerUuid, byte[] pcm) {
        return transcribe(ledgerUuid, pcm, AudioFormat.PCM);
    }

    public AiTranscriptionResp transcribe(String ledgerUuid, byte[] audio, AudioFormat format) {
        AiBookkeepingAccess.Context context = access.requireAllowed(ledgerUuid);
        try (var permit = limiter.acquire(context.user().getId())) {
            return transcribeAllowed(context, audio, format);
        }
    }

    public AiTranscriptionResp transcribeStream(String ledgerUuid, InputStream stream, long contentLength) {
        return transcribeStream(ledgerUuid, stream, contentLength, null, null);
    }

    public AiTranscriptionResp transcribeStream(String ledgerUuid, InputStream stream, long contentLength,
                                                String contentType) {
        return transcribeStream(ledgerUuid, stream, contentLength, contentType, null);
    }

    public AiTranscriptionResp transcribeStream(String ledgerUuid, InputStream stream, long contentLength,
                                                String contentType, Integer sampleRate) {
        AiBookkeepingAccess.Context context = access.requireAllowed(ledgerUuid);
        try (var permit = limiter.acquire(context.user().getId())) {
            if (contentLength > MAX_AUDIO_BYTES) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "录音超过 60 秒上限");
            }
            byte[] audio = stream.readNBytes(MAX_AUDIO_BYTES + 1);
            AudioFormat format = resolveFormat(contentType, audio);
            if (format == AudioFormat.PCM && sampleRate != null && sampleRate > 0
                    && sampleRate != 16000) {
                audio = resamplePcm16(audio, sampleRate, 16000);
            }
            return transcribeAllowed(context, audio, format);
        } catch (java.io.IOException error) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "录音读取失败");
        }
    }

    private byte[] resamplePcm16(byte[] pcm, int sourceRate, int targetRate) {
        int sourceSamples = pcm.length / 2;
        int targetSamples = (int) Math.round(sourceSamples * (double) targetRate / sourceRate);
        byte[] output = new byte[targetSamples * 2];
        for (int i = 0; i < targetSamples; i++) {
            double position = i * (double) sourceRate / targetRate;
            int index = (int) position;
            double fraction = position - index;
            int sample = readSample(pcm, index);
            if (index + 1 < sourceSamples) {
                sample = (int) Math.round(sample * (1 - fraction)
                        + readSample(pcm, index + 1) * fraction);
            }
            output[i * 2] = (byte) (sample & 0xFF);
            output[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return output;
    }

    private int readSample(byte[] pcm, int sampleIndex) {
        int offset = sampleIndex * 2;
        return (short) ((pcm[offset] & 0xFF) | ((pcm[offset + 1] & 0xFF) << 8));
    }

    private AiTranscriptionResp transcribeAllowed(AiBookkeepingAccess.Context context, byte[] audio,
                                                  AudioFormat format) {
        if (!config.textAvailable() || !config.voiceAvailable()) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "语音记账尚未配置");
        }
        validate(audio, format);
        limiter.consume("transcribe", context.user().getId());
        try {
            return new AiTranscriptionResp(speech.transcribe(audio, format.providerFormat));
        } catch (RuntimeException exception) {
            limiter.refund("transcribe", context.user().getId());
            throw exception;
        }
    }

    private void validate(byte[] audio, AudioFormat format) {
        if (audio == null || audio.length < 4) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "录音格式或时长无效");
        }
        if (format == AudioFormat.PCM) {
            if (audio.length < 2 || audio.length % 2 != 0
                    || audio.length > MAX_PCM_BYTES
                    || ((long) audio.length + 2) / 3 * 4 > MAX_BASE64_BYTES
                    || looksLikeFileHeader(audio)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "录音格式或时长无效");
            }
            return;
        }
        if (audio.length > MAX_AUDIO_BYTES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "录音超过 60 秒上限");
        }
    }

    private AudioFormat resolveFormat(String contentType, byte[] audio) {
        String type = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (type.isEmpty() || "application/octet-stream".equals(type) || "binary/octet-stream".equals(type)) {
            return detectContainerFormat(audio);
        }
        return switch (type) {
            case "audio/mp4", "audio/m4a", "audio/x-m4a" -> AudioFormat.M4A;
            case "audio/aac", "audio/x-aac", "audio/aac-adts" -> AudioFormat.AAC;
            case "audio/ogg", "audio/opus", "application/ogg" -> AudioFormat.OGG_OPUS;
            case "audio/mpeg", "audio/mp3" -> AudioFormat.MP3;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的录音格式");
        };
    }

    private AudioFormat detectContainerFormat(byte[] audio) {
        if (audio.length >= 8 && audio[4] == 'f' && audio[5] == 't' && audio[6] == 'y' && audio[7] == 'p') {
            return AudioFormat.M4A;
        }
        if (audio.length >= 2 && (audio[0] & 0xFF) == 0xFF && (audio[1] & 0xF6) == 0xF0) {
            return AudioFormat.AAC;
        }
        if (audio.length >= 4 && audio[0] == 'O' && audio[1] == 'g' && audio[2] == 'g' && audio[3] == 'S') {
            return AudioFormat.OGG_OPUS;
        }
        if (audio.length >= 3 && audio[0] == 'I' && audio[1] == 'D' && audio[2] == '3') {
            return AudioFormat.MP3;
        }
        return AudioFormat.PCM;
    }

    private boolean looksLikeFileHeader(byte[] pcm) {
        return (pcm[0] == 'R' && pcm[1] == 'I' && pcm[2] == 'F' && pcm[3] == 'F')
                || (pcm[0] == 'I' && pcm[1] == 'D' && pcm[2] == '3');
    }
}
