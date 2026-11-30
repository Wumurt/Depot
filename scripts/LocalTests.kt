import org.junit.Test
import java.lang.reflect.InvocationTargetException

fun main(suites: Array<String>) {
    var count = 0
    var failures = 0
    for (name in suites) {
        val suite = Class.forName(name)
        val methods = suite.declaredMethods.filter { it.isAnnotationPresent(Test::class.java) }.sortedBy { it.name }
        for (method in methods) {
            count++
            try {
                method.invoke(suite.getDeclaredConstructor().newInstance())
                println("PASS ${suite.simpleName}.${method.name}")
            } catch (failure: InvocationTargetException) {
                failures++
                System.err.println("FAIL ${suite.simpleName}.${method.name}")
                failure.targetException.printStackTrace()
            }
        }
    }
    check(count > 0) { "No tests discovered" }
    println("$count tests, $failures failures")
    check(failures == 0) { "Test suite failed" }
}
