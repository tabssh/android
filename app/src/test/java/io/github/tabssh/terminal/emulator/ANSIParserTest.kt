package io.github.tabssh.terminal.emulator

import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.MockitoAnnotations
import kotlin.test.assertEquals

/**
 * Comprehensive tests for ANSI escape sequence parsing
 */
class ANSIParserTest {
    
    @Mock
    private lateinit var mockBuffer: TerminalBuffer
    
    private lateinit var parser: ANSIParser
    
    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        // Give the mock a realistic terminal size so parser math that clamps to
        // the buffer dimensions (e.g. the scroll region's coerceAtMost(getRows()-1))
        // behaves like a real 24x80 terminal instead of a 0x0 default mock.
        Mockito.`when`(mockBuffer.getRows()).thenReturn(24)
        Mockito.`when`(mockBuffer.getCols()).thenReturn(80)
        parser = ANSIParser(mockBuffer)
    }
    
    @Test
    fun `test plain text processing`() {
        parser.processText("Hello World")

        // Verify each character was written ("Hello World" has l x3 and o x2).
        verify(mockBuffer).writeChar('H')
        verify(mockBuffer).writeChar('e')
        verify(mockBuffer, times(3)).writeChar('l')
        verify(mockBuffer, times(2)).writeChar('o')
        verify(mockBuffer).writeChar(' ')
        verify(mockBuffer).writeChar('W')
        verify(mockBuffer).writeChar('r')
        verify(mockBuffer).writeChar('d')
    }
    
    @Test
    fun `test control characters`() {
        parser.processText("Hello\nWorld\r")

        // "Hello World" characters plus LF/CR; l appears x3 and o x2.
        verify(mockBuffer).writeChar('H')
        verify(mockBuffer).writeChar('e')
        verify(mockBuffer, times(3)).writeChar('l')
        verify(mockBuffer, times(2)).writeChar('o')
        verify(mockBuffer).writeChar('\n')
        verify(mockBuffer).writeChar('W')
        verify(mockBuffer).writeChar('r')
        verify(mockBuffer).writeChar('d')
        verify(mockBuffer).writeChar('\r')
    }
    
    @Test
    fun `test cursor movement sequences`() {
        // moveCursor takes (deltaX, deltaY), so vertical motion belongs in the
        // second argument. These assertions previously encoded the opposite and
        // locked in an axis-swap bug in the parser.
        // Cursor up: ESC[A
        parser.processText("\u001B[A")
        verify(mockBuffer).moveCursor(0, -1)
        
        // Cursor down: ESC[B  
        parser.processText("\u001B[B")
        verify(mockBuffer).moveCursor(0, 1)
        
        // Cursor forward: ESC[C
        parser.processText("\u001B[C")
        verify(mockBuffer).moveCursor(1, 0)
        
        // Cursor back: ESC[D
        parser.processText("\u001B[D")
        verify(mockBuffer).moveCursor(-1, 0)
    }
    
    @Test
    fun `test cursor movement with parameters`() {
        // Cursor up 5 lines: ESC[5A
        parser.processText("\u001B[5A")
        verify(mockBuffer).moveCursor(0, -5)
        
        // Cursor forward 10 columns: ESC[10C
        parser.processText("\u001B[10C")
        verify(mockBuffer).moveCursor(10, 0)
    }
    
    @Test
    fun `test cursor positioning`() {
        // Set cursor position: ESC[10;20H
        parser.processText("\u001B[10;20H")
        // setCursorPositionAbsolute takes (x = column, y = row), so ESC[10;20H
        // (row 10, column 20, 1-based) must arrive as (19, 9). The parser used
        // to pass these the wrong way round. CUP goes through the absolute
        // setter so DECOM (origin mode) is honoured.
        verify(mockBuffer).setCursorPositionAbsolute(19, 9)
        
        // Home position: ESC[H (equivalent to ESC[1;1H)
        parser.processText("\u001B[H")
        verify(mockBuffer).setCursorPositionAbsolute(0, 0)
    }
    
    @Test
    fun `test screen clearing`() {
        // Clear entire screen: ESC[2J
        parser.processText("\u001B[2J")
        verify(mockBuffer).clearScreen()
        
        // Clear from cursor to end: ESC[J (or ESC[0J)
        parser.processText("\u001B[J")
        verify(mockBuffer).clearToEndOfScreen()
        
        // Clear from beginning to cursor: ESC[1J
        parser.processText("\u001B[1J")
        verify(mockBuffer).clearToBeginningOfScreen()
    }
    
    @Test
    fun `test line clearing`() {
        // Clear entire line: ESC[2K
        parser.processText("\u001B[2K")
        verify(mockBuffer).clearLine()
        
        // Clear from cursor to end of line: ESC[K (or ESC[0K)
        parser.processText("\u001B[K")
        // This would verify clearToEndOfLine() if it existed
        
        // Clear from beginning of line to cursor: ESC[1K  
        parser.processText("\u001B[1K")
        // This would verify clearToBeginningOfLine() if it existed
    }
    
    @Test
    fun `test color sequences`() {
        // Set foreground red: ESC[31m
        parser.processText("\u001B[31m")
        verify(mockBuffer).setCharacterAttributes(fgColor = 1)
        
        // Set background blue: ESC[44m
        parser.processText("\u001B[44m")
        verify(mockBuffer).setCharacterAttributes(bgColor = 4)
        
        // Reset attributes: ESC[0m or ESC[m
        parser.processText("\u001B[0m")
        verify(mockBuffer).resetCharacterAttributes()
    }
    
    @Test
    fun `test text attributes`() {
        // Bold: ESC[1m
        parser.processText("\u001B[1m")
        verify(mockBuffer).setCharacterAttributes(bold = true)
        
        // Underline: ESC[4m
        parser.processText("\u001B[4m")
        verify(mockBuffer).setCharacterAttributes(underline = true)
        
        // Reverse: ESC[7m
        parser.processText("\u001B[7m")
        verify(mockBuffer).setCharacterAttributes(reverse = true)
        
        // Blink: ESC[5m
        parser.processText("\u001B[5m")
        verify(mockBuffer).setCharacterAttributes(blink = true)
    }
    
    @Test
    fun `test bright colors`() {
        // Bright red foreground: ESC[91m
        parser.processText("\u001B[91m")
        verify(mockBuffer).setCharacterAttributes(fgColor = 9)
        
        // Bright blue background: ESC[104m
        parser.processText("\u001B[104m")
        verify(mockBuffer).setCharacterAttributes(bgColor = 12)
    }
    
    @Test
    fun `test multiple parameters`() {
        // Bold red on blue background: ESC[1;31;44m
        parser.processText("\u001B[1;31;44m")
        verify(mockBuffer).setCharacterAttributes(bold = true)
        verify(mockBuffer).setCharacterAttributes(fgColor = 1)
        verify(mockBuffer).setCharacterAttributes(bgColor = 4)
    }
    
    @Test
    fun `test scroll region`() {
        // Set scroll region from line 5 to 20: ESC[5;20r
        parser.processText("\u001B[5;20r")
        // Convert to 0-based
        verify(mockBuffer).setScrollRegion(4, 19)
    }
    
    @Test
    fun `test alternate screen sequences`() {
        // Enter alternate screen: ESC[?1049h
        parser.processText("\u001B[?1049h")
        verify(mockBuffer).useAlternateScreen(true)
        
        // Exit alternate screen: ESC[?1049l
        parser.processText("\u001B[?1049l")
        verify(mockBuffer).useAlternateScreen(false)
    }
    
    @Test
    fun `test cursor save restore sequences`() {
        // Save cursor: ESC7
        parser.processText("\u001B7")
        verify(mockBuffer).saveCursor()
        
        // Restore cursor: ESC8
        parser.processText("\u001B8")
        verify(mockBuffer).restoreCursor()
        
        // Also test CSI versions
        parser.processText("\u001B[s") // Save
        verify(mockBuffer, times(2)).saveCursor()
        
        parser.processText("\u001B[u") // Restore
        verify(mockBuffer, times(2)).restoreCursor()
    }
    
    @Test
    fun `test complex sequences with mixed content`() {
        val complexText = "Normal text\u001B[31mRed text\u001B[0m\u001B[2J\u001B[H\u001B[1mBold text"
        parser.processText(complexText)
        
        // Should handle: normal text, color change, reset, clear screen, home, bold
        // Red
        verify(mockBuffer).setCharacterAttributes(fgColor = 1)
        verify(mockBuffer).resetCharacterAttributes()
        verify(mockBuffer).clearScreen()
        verify(mockBuffer).setCursorPositionAbsolute(0, 0)
        verify(mockBuffer).setCharacterAttributes(bold = true)
    }
    
    @Test
    fun `test malformed sequences handling`() {
        // Parser should gracefully handle malformed but complete sequences.
        parser.processText("\u001B[999X") // Invalid sequence
        parser.processText("\u001B[;;;;;m") // Multiple empty parameters

        // Should not crash and should continue processing.
        parser.processText("Valid text")
        verify(mockBuffer).writeChar('V')

        // A lone ESC is an incomplete sequence: the parser correctly keeps
        // the escape state open (streaming continuation), so it is exercised
        // last, where there is no following character for it to consume.
        parser.processText("\u001B")
    }
    
    @Test
    fun `DECTCEM toggles cursor visibility`() {
        parser.processText("\u001B[?25l")
        verify(mockBuffer).setCursorVisible(false)

        parser.processText("\u001B[?25h")
        verify(mockBuffer).setCursorVisible(true)
    }

    @Test
    fun `multi-byte UTF-8 split across chunks is decoded once`() {
        // "é" is 0xC3 0xA9. Feeding the two bytes in separate reads previously
        // produced two U+FFFD replacement characters.
        parser.processInput(byteArrayOf(0xC3.toByte()))
        parser.processInput(byteArrayOf(0xA9.toByte()))

        verify(mockBuffer).writeChar('\u00E9')
        verify(mockBuffer, Mockito.never()).writeChar('\uFFFD')
    }

    @Test
    fun `whole multi-byte UTF-8 in one chunk still decodes`() {
        parser.processInput("héllo".toByteArray(Charsets.UTF_8))
        verify(mockBuffer).writeChar('\u00E9')
        verify(mockBuffer, times(2)).writeChar('l')
    }

    @Test
    fun `test 256 color support`() {
        // 256-color foreground: ESC[38;5;196m (bright red)
        parser.processText("\u001B[38;5;196m")
        // Should map to appropriate 16-color equivalent
        
        // RGB color: ESC[38;2;255;0;0m (red)
        parser.processText("\u001B[38;2;255;0;0m")
        // Should map to appropriate 16-color equivalent
    }
}
