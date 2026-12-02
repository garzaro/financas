package com.cleber.financas.api.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.cleber.financas.api.dto.LancamentoDTO;
import com.cleber.financas.model.entity.Lancamento;
import com.cleber.financas.model.entity.Usuario;
import com.cleber.financas.model.repository.LancamentoRepository;
import com.cleber.financas.model.repository.UsuarioRepository;
import com.cleber.financas.service.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LancamentoSegurancaIntegrationTest {

    private static final String API_LANCAMENTO = "/api/Fp/lancamento";
    private static final MediaType JSON = MediaType.APPLICATION_JSON;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UsuarioRepository usuarioRepository;

    @Autowired
    private LancamentoRepository lancamentoRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private Usuario usuarioLogado;
    private LancamentoDTO dto;

    @BeforeEach
    void setUp() {
        lancamentoRepository.deleteAll();
        usuarioLogado = criarUsuario("logado");
        dto = LancamentoDTO.builder()
                .descricao("Lancamento de teste")
                .mes(11)
                .ano(2026)
                .valor(new BigDecimal("100.00"))
                .tipoLancamento("DESPESA")
                .statusLancamento("EFETIVADO")
                .build();
    }

    @Test
    void usuarioExistenteSemLoginNaoSalvaLancamentoNoUsuarioLogado() throws Exception {
        /* O atacante existe no banco, mas nao envia token. */
        Usuario usuarioSemLogin = criarUsuario("sem-login");
        /**execucao - acao**/
        mvc.perform(post(API_LANCAMENTO + "/reg/lancamento")
                        .contentType(JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isUnauthorized());
        /**verificacao**/
        List<Lancamento> salvos = lancamentoRepository.findAll();
        assertThat(salvos).isEmpty();
        assertThat(salvos).noneMatch(l -> l.getUsuario().getUuid().equals(usuarioLogado.getUuid()));
        assertThat(salvos).noneMatch(l -> l.getUsuario().getUuid().equals(usuarioSemLogin.getUuid()));
    }

    @Test
    void usuarioLogadoSalvaLancamentoComProprioEmail() throws Exception {
        String token = jwtService.gerarToken(usuarioLogado, List.of("ROLE_USER"));

        mvc.perform(post(API_LANCAMENTO + "/reg/lancamento")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isCreated());

        List<Lancamento> salvos = lancamentoRepository.findAll();
        assertThat(salvos).hasSize(1);
        assertThat(salvos.get(0).getUsuario().getUuid()).isEqualTo(usuarioLogado.getUuid());
    }

    private Usuario criarUsuario(String prefixo) {
        String sufixo = UUID.randomUUID().toString();
        return usuarioRepository.save(Usuario.builder()
                .nomeCompleto("Usuario " + prefixo)
                .cpf(UUID.randomUUID().toString().replace("-", "").substring(0, 11))
                .nomeUsuario(prefixo + sufixo)
                .email(prefixo + "-" + sufixo + "@gmail.com")
                .senha(passwordEncoder.encode("Senha@123"))
                .isAtivo(true)
                .build());
    }
}
