package dev.kiselka.agent.imagegen;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

/**
 * Раздача готовых файлов навыка веб-чату: GET /files/imagegen/&lt;имя&gt;.
 * Настольный чат читает файлы с диска напрямую, веб-чату нужны URL.
 */
@Configuration
public class ImageGenFileServer implements WebMvcConfigurer {

    private final ImageGenProperties props;

    public ImageGenFileServer(ImageGenProperties props) {
        this.props = props;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path outputDir = props.resolveOutputDir();
        registry.addResourceHandler("/files/imagegen/**")
                .addResourceLocations("file:" + outputDir + "/")
                .setCachePeriod(3600);
    }
}
