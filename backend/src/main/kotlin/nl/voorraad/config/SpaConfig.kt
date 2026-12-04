// implements: [deployment.containers, AC59, T25] — één image: Spring Boot serveert de gebouwde Angular-statics; client-routes (zonder extensie) vallen terug op index.html
package nl.voorraad.config

import org.springframework.context.annotation.Configuration
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.resource.PathResourceResolver

@Configuration(proxyBeanMethods = false)
class SpaConfig : WebMvcConfigurer {
    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        registry.addResourceHandler("/**").addResourceLocations("classpath:/static/").resourceChain(true).addResolver(object : PathResourceResolver() {
            override fun getResource(resourcePath: String, location: Resource): Resource? {
                val index = ClassPathResource("static/index.html").takeIf { it.exists() }
                if (resourcePath.isEmpty() || resourcePath == "/") return index
                val file = location.createRelative(resourcePath)
                if (file.exists() && file.isReadable) return file
                // API, actuator en bestanden met extensie krijgen nooit index.html (een ontbrekende .js moet 404 zijn)
                if (resourcePath.startsWith("api/") || resourcePath.startsWith("actuator") || resourcePath.substringAfterLast('/').contains('.')) return null
                return index
            }
        })
    }
}
