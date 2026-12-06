package com.animeapi.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serve as imagens do armazenamento local como recursos estáticos.
 *
 * O upload salva os arquivos em {@code <base-path>/images/<uuid>.ext} e o
 * banco guarda o caminho relativo ({@code images/xxx.jpg}), mas sem um
 * resource handler o Spring procurava o arquivo apenas nos locais estáticos
 * padrão do classpath e respondia {@code NoResourceFoundException} para
 * {@code GET /images/**}. O {@code SecurityConfig} já libera o caminho
 * ({@code permitAll}), só faltava servir o arquivo.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${app.storage.local.base-path:./uploads}")
    private String localBasePath;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/images/**")
                .addResourceLocations("file:" + localBasePath + "/images/");
        // Legendas WebVTT extraídas dos vídeos, em <base-path>/subtitles/<episodeId>/.
        registry.addResourceHandler("/subtitles/**")
                .addResourceLocations("file:" + localBasePath + "/subtitles/");
    }
}
