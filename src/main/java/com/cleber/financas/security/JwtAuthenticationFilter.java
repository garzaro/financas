package com.cleber.financas.security;

import java.io.IOException;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.cleber.financas.service.JwtService;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Filtro de autenticação JWT executado uma vez por requisição.
 * Intercepta cada requisição HTTP, antes do processamento pelo controller, para
 *  extrair e validar o token JWT do cabeçalho Authorization e estabelecer a
 * identidade do usuário no contexto de segurança do Spring Security.
 *
 * <p>Verifica o cabeçalho {@code Authorization}, extrai o token {@code Bearer},
 * valida o token com {@link JwtService}, carrega o usuário correspondente via
 * {@link UserDetailsService} e, quando autenticado e habilitado, registra o
 * {@link UsernamePasswordAuthenticationToken} no {@link SecurityContextHolder}.
 * Requisições sem token ou com token inválido seguem o fluxo sem autenticação,
 * limpando o contexto de segurança quando necessário.</p>
 *
 * Em linhas gerais ele intercepta a requisição, verifica se o token é válido, decodifica e,
 * caso seja, autentica o usuário que esta dentro do token no contexto de segurança do Spring Security.
 */

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    private final SecurityUserDetailsService securityUserDetailsService;

     /**cria as depedencias do filtro**/
    public JwtAuthenticationFilter(
            JwtService jwtService,
            SecurityUserDetailsService securityUserDetailsService) {
        this.jwtService = jwtService;
        this.securityUserDetailsService = securityUserDetailsService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String caminho = request.getServletPath();
        return caminho.equals("/api/auth/refresh")
                || caminho.equals("/api/auth/login");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {
        /**la no frontend quabdo fazer a chamda da api vai um header autorization**/
        String authHeader = request.getHeader("Authorization");

        if (authHeader == null || authHeader.isBlank() ||
                !authHeader.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (SecurityContextHolder.getContext()
                .getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }

        String jwt = authHeader.substring(BEARER_PREFIX.length()).trim();

        String emailLoggedUser = jwtService.obterLoginUsuario(jwt); //ja sabe se é válido
        if (emailLoggedUser != null) {
            //carrega o usuário
            UserDetails usuarioAutenticado = securityUserDetailsService
                    .loadUserByUsername(emailLoggedUser);

            if (usuarioAutenticado != null && usuarioAutenticado.isEnabled()) {
                // transforma num token de autenticação do spring security
                UsernamePasswordAuthenticationToken user =
                        new UsernamePasswordAuthenticationToken(
                                usuarioAutenticado,
                                null, //credential pode ser nula
                                usuarioAutenticado.getAuthorities()
                        );
                // cria a autentica e registra o token no contexto de segurança do spring security
                user.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request));
                // registra o usuário autenticado no contexto de segurança do spring security
                SecurityContextHolder.getContext().setAuthentication(user);
            }
        }

        filterChain.doFilter(request, response);
    }
}


// NÃO USAR
//catch (JwtException | IllegalArgumentException | AuthenticationException ex) {
//             logger.debug("Não autenticado via access token", ex);
//             SecurityContextHolder.clearContext();
//         } catch (Exception ex) {
//             logger.debug("Não autenticado via access token", ex);
//             SecurityContextHolder.clearContext();
//         }
