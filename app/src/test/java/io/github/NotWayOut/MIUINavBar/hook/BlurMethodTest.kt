package io.github.NotWayOut.MIUINavBar.hook

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.InvocationTargetException

class BlurMethodTest {
    private open class Parent {
        private fun radius(value: Int): Int {
            require(value >= 0)
            return value + 1
        }
        private fun radius(value: String): String = value.uppercase()
    }
    private class Child : Parent()
    private class Missing
    private class Other {
        private fun radius(value: Int) = value * 2
    }

    @Test fun methodLookupIsCachedIncludingPrivateAncestorAndOverload() {
        val integers = BlurMethod("radius", java.lang.Integer.TYPE)
        val strings = BlurMethod("radius", String::class.java)
        val type = Child::class.java
        val method = integers.get(type)
        assertEquals(Parent::class.java, method.declaringClass)
        assertSame(method, integers.get(type))
        assertEquals(36, method.invoke(Child(), 35))
        assertEquals("TEST", strings.get(type).invoke(Child(), "test"))
        assertEquals(70, integers.get(Other::class.java).invoke(Other(), 35))
        assertSame(method, integers.get(type))
    }

    @Test fun cachedFailureIsReusedAndDoesNotPoisonOtherClassesOrSignatures() {
        val integers = BlurMethod("radius", java.lang.Integer.TYPE)
        val miss = runCatching { integers.get(Missing::class.java) }.exceptionOrNull()
        assertTrue(miss is NoSuchMethodException)
        repeat(5) {
            assertSame(miss, runCatching { integers.get(Missing::class.java) }.exceptionOrNull())
        }
        assertTrue(runCatching { BlurMethod("radius").get(Child::class.java) }.isFailure)
        assertEquals(30, integers.get(Child::class.java).invoke(Child(), 29))
    }

    @Test fun failedInvocationCanRetryWithoutRepeatingLookup() {
        val integers = BlurMethod("radius", java.lang.Integer.TYPE)
        val method = integers.get(Child::class.java)
        val failure = runCatching { method.invoke(Child(), -1) }.exceptionOrNull()
        assertTrue(failure is InvocationTargetException)
        val retry = integers.get(Child::class.java)
        assertSame(method, retry)
        assertEquals(10, retry.invoke(Child(), 9))
    }
}
