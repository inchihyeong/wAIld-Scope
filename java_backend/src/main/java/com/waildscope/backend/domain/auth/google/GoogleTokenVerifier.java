package com.waildscope.backend.domain.auth.google;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;

/**
 * 앱/React 가 보낸 구글 ID Token 을 구글 공개키로 검증하고 사용자 정보를 추출한다.
 * audience(=우리 앱의 클라이언트 ID) 검증까지 포함한다.
 */
@Component
public class GoogleTokenVerifier {

    private final GoogleIdTokenVerifier verifier;

    public GoogleTokenVerifier(AppProperties props) {
        this.verifier = new GoogleIdTokenVerifier.Builder(
                new NetHttpTransport(), GsonFactory.getDefaultInstance())
                .setAudience(Collections.singletonList(props.google().clientId()))
                .build();
    }

    public GoogleUserInfo verify(String idTokenString) {
        try {
            GoogleIdToken idToken = verifier.verify(idTokenString);
            if (idToken == null) {
                throw new BusinessException(ErrorCode.INVALID_ID_TOKEN);
            }
            GoogleIdToken.Payload payload = idToken.getPayload();
            return new GoogleUserInfo(
                    payload.getSubject(),
                    payload.getEmail(),
                    (String) payload.get("name"),
                    (String) payload.get("picture")
            );
        } catch (GeneralSecurityException | IOException e) {
            throw new BusinessException(ErrorCode.INVALID_ID_TOKEN, "구글 토큰 검증에 실패했습니다.");
        } catch (IllegalArgumentException e) {
            // JWT 형식 자체가 깨진 경우 파싱 단계에서 터진다. 이것도 잘못된 토큰이지 서버 오류가 아니다.
            throw new BusinessException(ErrorCode.INVALID_ID_TOKEN);
        }
    }
}
