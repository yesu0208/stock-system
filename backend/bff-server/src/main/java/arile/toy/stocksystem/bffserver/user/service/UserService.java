package arile.toy.stocksystem.bffserver.user.service;

import arile.toy.stocksystem.bffserver.common.tx.AfterCommit;
import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpLockedException;
import arile.toy.stocksystem.bffserver.exception.user.NicknameAlreadyExistsException;
import arile.toy.stocksystem.bffserver.exception.user.PasswordMismatchException;
import arile.toy.stocksystem.bffserver.exception.user.UserAlreadyExistsException;
import arile.toy.stocksystem.bffserver.exception.user.UserNotFoundException;
import arile.toy.stocksystem.bffserver.security.cookie.RefreshTokenCookieWriter;
import arile.toy.stocksystem.bffserver.security.repository.RefreshTokenRepository;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.LoginAttemptService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.security.totp.LoginOtpTicketStore;
import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.stomp.session.WebSocketSessionRevocationBroadcaster;
import arile.toy.stocksystem.bffserver.user.dto.*;
import arile.toy.stocksystem.bffserver.user.entity.UserEntity;
import arile.toy.stocksystem.bffserver.user.notifier.SlackNotifier;
import arile.toy.stocksystem.bffserver.user.outbox.UserEventOutboxEntity;
import arile.toy.stocksystem.bffserver.user.outbox.UserEventOutboxRepository;
import arile.toy.stocksystem.bffserver.user.repository.UserRepository;
import arile.toy.stocksystem.bffserver.user.storage.ProfileImageStorage;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserService implements UserDetailsService {

    private final UserRepository userRepository;
    private final BCryptPasswordEncoder bCryptPasswordEncoder;
    private final JwtService jwtService;
    private final UserEventOutboxRepository userEventOutboxRepository;   // 가입 이벤트는 outbox 로
    private final RefreshTokenRepository refreshTokenRepository;
    private final ProfileImageStorage profileImageStorage;
    private final SlackNotifier slackNotifier;
    private final TokenRevocationService tokenRevocationService;
    private final LoginAttemptService loginAttemptService;   // 로그인 실패 잠금
    private final RefreshTokenCookieWriter refreshTokenCookieWriter;
    private final WebSocketSessionRevocationBroadcaster sessionRevocationBroadcaster;   // 토큰 폐기 시 모든 인스턴스의 연결 끊기
    private final TotpService totpService;
    private final LoginOtpTicketStore loginOtpTicketStore;

    @Override
    public UserDetails loadUserByUsername(String username) throws UserNotFoundException {
        return getUserEntityByUsername(username);
    }

    public UserDto getUserByUsername(String username) {
        var userEntity = userRepository.findByUsername(username)
                .orElseThrow(UserNotFoundException::new);
        return UserDto.fromEntity(userEntity);
    }

    // 회원 저장과 가입 이벤트 기록을 한 트랜잭션으로 (저장 후 바로 발행하면 발행 실패 시 계좌 없는 회원이 생긴다)
    @Transactional
    public UserDto signUp(UserSignUpRequest userSignUpRequest) {
        userRepository.findByUsername(userSignUpRequest.username())
                .ifPresent(userEntity -> {
                    throw new UserAlreadyExistsException();
                });

        if (userRepository.existsByNickname(userSignUpRequest.nickname())) {
            throw new NicknameAlreadyExistsException();
        }

        var userEntity = userRepository.save(
                UserEntity.of(
                        userSignUpRequest.username(),
                        bCryptPasswordEncoder.encode(userSignUpRequest.password()),
                        userSignUpRequest.nickname()
                )
        );

        // 같은 트랜잭션에 이벤트를 기록 → 커밋되면 UserEventOutboxPublisher 가 발행될 때까지 재시도
        userEventOutboxRepository.save(UserEventOutboxEntity.userCreated(userEntity.getUsername()));

        // Slack 알림은 커밋된 뒤에 (트랜잭션을 외부 HTTP 응답까지 붙잡지 않게)
        AfterCommit.run("sign-up slack " + userEntity.getUsername(), () ->
                slackNotifier.notifySignUp(userEntity.getUsername(), userEntity.getNickname(), userEntity.getCreatedDateTime()));

        return UserDto.fromEntity(userEntity);
    }

    public UserAuthenticationResponse authenticate(UserLoginRequest userLoginRequest, HttpServletResponse response) {
        String username = userLoginRequest.username();

        // 5번 실패하면 10분 잠금 (비밀번호 확인 전에 검사 → 잠긴 동안은 맞는 비밀번호도 거절)
        loginAttemptService.checkNotLocked(username);

        var userEntity = userRepository.findByUsername(username).orElse(null);
        if (userEntity == null
                || !bCryptPasswordEncoder.matches(userLoginRequest.password(), userEntity.getPassword())) {
            loginAttemptService.recordFailure(username);   // 없는 아이디도 같은 응답·같은 기록
            throw new UserNotFoundException();
        }
        loginAttemptService.reset(username);

        // 2단계 인증을 쓰면 토큰 대신 확인표만 주고, OTP 번호까지 맞아야 토큰을 발급 (authenticateWithOtp)
        if (totpService.isEnabled(username)) {
            return UserAuthenticationResponse.otpRequired(loginOtpTicketStore.issue(username));
        }
        return issueTokens(userEntity, response);
    }

    /**
     * 로그인 2단계: 비밀번호를 통과한 확인표 + OTP 번호(또는 복구 코드)
     *  - 확인표가 없거나 5분이 지났으면 410 (처음부터 다시 로그인)
     *  - 번호가 틀리면 400 (확인표는 남겨 다시 입력 가능), 5번 틀려 잠기면 확인표를 지우고 429
     */
    public UserAuthenticationResponse authenticateWithOtp(OtpLoginRequest request, HttpServletResponse response) {
        String username = loginOtpTicketStore.find(request.otpTicket())
                .orElseThrow(() -> new ClientErrorException(HttpStatus.GONE, "로그인 확인 시간이 지났습니다.\n처음부터 다시 로그인해 주세요."));
        try {
            totpService.verifyCodeOrRecovery(username, request.code());
        } catch (TotpLockedException e) {
            loginOtpTicketStore.delete(request.otpTicket());
            throw e;
        }
        loginOtpTicketStore.delete(request.otpTicket());
        return issueTokens(getUserEntityByUsername(username), response);
    }

    private UserAuthenticationResponse issueTokens(UserEntity userEntity, HttpServletResponse response) {
        var accessToken = jwtService.generateAccessToken(userEntity);
        issueRefreshToken(userEntity, response);
        return new UserAuthenticationResponse(accessToken);
    }

    /** 비밀번호가 맞는지만 확인 (추가 인증), 없는 사용자면 false */
    public boolean matchesPassword(String username, String rawPassword) {
        return userRepository.findByUsername(username)
                .map(user -> bCryptPasswordEncoder.matches(rawPassword, user.getPassword()))
                .orElse(false);
    }

    /**
     * 비밀번호 변경 직후 이 브라우저에 새 리프레시 토큰 발급 (다른 기기의 토큰은 이미 폐기됨)
     * 프론트는 이어서 /auth/refresh 로 새 액세스 토큰을 받아 로그인 상태를 유지
     */
    public void reissueRefreshToken(String username, HttpServletResponse response) {
        issueRefreshToken(getUserEntityByUsername(username), response);
    }

    private void issueRefreshToken(UserDetails user, HttpServletResponse response) {
        var refreshToken = jwtService.generateRefreshToken(user);
        String jti = jwtService.getJtiFromRefreshToken(refreshToken);

        refreshTokenRepository.save(jti, user.getUsername(), jwtService.getRefreshValidity());

        // Secure·SameSite·Path 는 RefreshTokenCookieWriter 한곳에서
        refreshTokenCookieWriter.write(response, refreshToken, jwtService.getRefreshValidity());
    }

    @Transactional
    public UserDto changePassword(String username, ChangePasswordRequest request) {
        var userEntity = getUserEntityByUsername(username);

        if (!bCryptPasswordEncoder.matches(request.currentPassword(), userEntity.getPassword())) {
            throw new PasswordMismatchException();
        }

        userEntity.changePassword(bCryptPasswordEncoder.encode(request.newPassword()));

        // 비밀번호를 바꾸면 이전에 발급된 토큰(다른 기기 포함)은 더 쓸 수 없게 (커밋 후)
        revokeAllSessions(username, "password changed");

        return UserDto.fromEntity(userEntity);
    }

    /**
     * 이 사용자의 모든 세션을 끊음 (트랜잭션 안에서 부르면 커밋 뒤에)
     *  - 액세스 토큰: 지금 이전 발급분 무효 / 리프레시 토큰: 전부 삭제 / 열린 WebSocket: 모든 인스턴스에서 끊음(재연결 때 다시 확인)
     * @param reason 로그에 남길 이유 (비밀번호 변경, 리프레시 토큰 재사용 등)
     */
    public void revokeAllSessions(String username, String reason) {
        Instant revokedAt = Instant.now();
        AfterCommit.run("revoke tokens " + username, () -> {
            tokenRevocationService.revokeTokensIssuedBefore(username, revokedAt);
            refreshTokenRepository.deleteAllByUsername(username);
            sessionRevocationBroadcaster.broadcast(username);
            log.info("Revoked all sessions. username={}, reason={}", username, reason);
        });
    }

    @Transactional
    public UserDto changeNickname(String username, ChangeNicknameRequest request) {
        var userEntity = getUserEntityByUsername(username);

        if (!userEntity.getNickname().equals(request.nickname())
                && userRepository.existsByNickname(request.nickname())) {
            throw new NicknameAlreadyExistsException();
        }

        userEntity.changeNickname(request.nickname());

        return UserDto.fromEntity(userEntity);
    }

    @Transactional
    public UserDto changeProfileImage(String username, MultipartFile file) {
        var userEntity = getUserEntityByUsername(username);

        String imageUrl = profileImageStorage.store(file, username);
        userEntity.changeProfileImageUrl(imageUrl);

        return UserDto.fromEntity(userEntity);
    }

    private UserEntity getUserEntityByUsername(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new UserNotFoundException(username));
    }

    public List<UserDto> getAllUsers() {
        return userRepository.findAll()
                .stream()
                .map(UserDto::fromEntity)
                .toList();
    }

    public boolean isUsernameExists(String username) {
        return userRepository.findByUsername(username).isPresent();
    }

    public boolean isNicknameExists(String nickname) {
        return userRepository.existsByNickname(nickname);
    }
}