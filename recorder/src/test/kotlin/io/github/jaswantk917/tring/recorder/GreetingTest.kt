package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingTest {
    @Test
    fun `Hindi words get the Hindi voice`() = assertEquals("hi", Greeting.languageOf(Greeting.HELLO).language)

    @Test
    fun `English or Hinglish gets the Indian English voice`() {
        assertEquals("en", Greeting.languageOf("Hi, I can't pick up right now. Tell me who you are after the beep.").language)
        assertEquals("IN", Greeting.languageOf("Namaste, abhi baat nahi ho payegi").country)
    }

    @Test
    fun `a few Hindi words in English still get the Hindi voice`() = assertEquals("hi", Greeting.languageOf("Hello, अभी busy हूँ").language)

    @Test
    fun `the Meeting mode default opener uses the Hindi voice`() {
        assertEquals("hi", Greeting.languageOf(Greeting.MEETING).language)
        assertEquals(Greeting.MEETING, Greeting.defaultText(Greeting.Kind.Meeting))
    }
}
