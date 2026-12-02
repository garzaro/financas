package com.cleber.financas.api.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.cleber.financas.api.dto.DadosRefreshToken;
import com.cleber.financas.api.dto.RequestLoginDTO;
import com.cleber.financas.model.entity.Usuario;
import com.cleber.financas.model.repository.UsuarioRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class RefreshRotationIntegrationTest {

    private static final String API = "/api/auth";
    private static final MediaType JSON = MediaType.APPLICATION_JSON;
    private static final String SENHA = "senhaAtual123";
    private static final long TOKEN_TTL_SECONDS = 144 * 60L;

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.url",
                () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UsuarioRepository usuarioRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    @Qualifier("refreshTokenRedisTemplate")
    private RedisTemplate<String, DadosRefreshToken> refreshTokenRedisTemplate;

    @Autowired
    @Qualifier("refreshRotationScript")
    private RedisScript<Long> refreshRotationScript;

    private String email;

    @BeforeEach
    void setUp() {
        email = "rotacao-" + UUID.randomUUID() + "@example.com";
        usuarioRepository.save(Usuario.builder()
                .nomeCompleto("Teste Rotacao")
                .cpf(UUID.randomUUID().toString().replace("-", "").substring(0, 11))
                .nomeUsuario("rotacao")
                .email(email)
                .senha(passwordEncoder.encode(SENHA))
                .isAtivo(true)
                .build());
    }

    @Test
    void rotacaoValidaEmiteNovoParDeTokens() throws Exception {
        Cookie antigo = signIn().getResponse().getCookie("refresh_token");
        assertThat(antigo).isNotNull();
        DadosRefreshToken dadosAntigos = dadosDoToken(antigo.getValue());
        assertThat(dadosAntigos).isNotNull();
        String familiaId = dadosAntigos.familiaId().toString();

        MvcResult refresh = mvc.perform(post(API + "/refresh").cookie(antigo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.nomeUsuario").isNotEmpty())
                .andReturn();

        Cookie novo = refresh.getResponse().getCookie("refresh_token");
        assertThat(novo).isNotNull();
        assertThat(novo.getValue()).isNotEqualTo(antigo.getValue());

        DadosRefreshToken dadosNovos = dadosDoToken(novo.getValue());
        assertThat(dadosNovos).isNotNull();
        assertThat(dadosNovos.status()).isEqualTo(DadosRefreshToken.Status.ATIVO);
        assertThat(dadosNovos.familiaId().toString()).isEqualTo(familiaId);

        Long ttl = refreshTokenRedisTemplate.getExpire(
                "refresh:token:" + hash(novo.getValue()), TimeUnit.SECONDS);
        assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(TOKEN_TTL_SECONDS);

        assertThat(stringRedisTemplate.opsForSet()
                .isMember("refresh:family:" + familiaId, hash(novo.getValue()))).isTrue();
    }

    @Test
    void reuseDoTokenAntigoRetorna403ERevogaFamilia() throws Exception {
        Cookie antigo = signIn().getResponse().getCookie("refresh_token");
        assertThat(antigo).isNotNull();

        Cookie novo = mvc.perform(post(API + "/refresh").cookie(antigo))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getCookie("refresh_token");
        assertThat(novo).isNotNull();

        mvc.perform(post(API + "/refresh").cookie(antigo))
                .andExpect(status().isForbidden());

        assertThat(refreshTokenRedisTemplate.hasKey("refresh:token:" + hash(antigo.getValue()))).isFalse();
        assertThat(refreshTokenRedisTemplate.hasKey("refresh:token:" + hash(novo.getValue()))).isFalse();
    }

    @Test
    void tokenDesconhecidoRetorna401() throws Exception {
        mvc.perform(post(API + "/refresh")
                        .cookie(new Cookie("refresh_token", "token-que-nao-existe")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.mensagem")
                        .value("Refresh token não encontrado ou expirado"));
    }

    @Test
    void scriptComTtlCitadoRetornaFalhaSemAlterarTokenAntigo() {
        UUID usuarioId = UUID.randomUUID();
        UUID familiaId = UUID.randomUUID();
        String tokenKey = "refresh:token:" + hash("token-regressao");
        String novoTokeKey = "refresh:token:novo-regressao";

        refreshTokenRedisTemplate.opsForValue().set(tokenKey,
                new DadosRefreshToken(usuarioId, familiaId, DadosRefreshToken.Status.ATIVO,
                        "127.0.0.1", "JUnit", Instant.now()),
                Duration.ofMinutes(10));

        Long resultado = stringRedisTemplate.execute(
                refreshRotationScript,
                List.of(tokenKey, "refresh:family:" + familiaId,
                        "refresh:user:" + usuarioId, novoTokeKey),
                "\"60000\"", "\"60000\"", "novoHash", "{}");

        assertThat(resultado).isEqualTo(-1L);
        assertThat(refreshTokenRedisTemplate.hasKey(novoTokeKey)).isFalse();

        DadosRefreshToken depois = refreshTokenRedisTemplate.opsForValue().get(tokenKey);
        assertThat(depois).isNotNull();
        assertThat(depois.status()).isEqualTo(DadosRefreshToken.Status.ATIVO);

        Long ttl = refreshTokenRedisTemplate.getExpire(tokenKey, TimeUnit.SECONDS);
        assertThat(ttl).isNotNull().isBetween(500L, 600L);
    }

    private MvcResult signIn() throws Exception {
        return mvc.perform(post(API + "/sign-in")
                        .contentType(JSON)
                        .content(objectMapper.writeValueAsString(
                                new RequestLoginDTO(email, SENHA))))
                .andExpect(status().isOk())
                .andReturn();
    }

    private DadosRefreshToken dadosDoToken(String rawToken) {
        return refreshTokenRedisTemplate.opsForValue().get("refresh:token:" + hash(rawToken));
    }

    private String hash(String rawToken) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
