// implements: [T1]
package nl.voorraad

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class VoorraadApplication

fun main(args: Array<String>) {
    runApplication<VoorraadApplication>(*args)
}
