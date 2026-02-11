package com.aria.app.ui.theme

import androidx.compose.ui.graphics.Color

// Terminal Background Colors (OpenCode TUI palette)
val TerminalBgPrimary = Color(0xFF1A1918)      // Main background
val TerminalBgSecondary = Color(0xFF211E1E)    // Elevated surfaces / cards
val TerminalBgTertiary = Color(0xFF2D2A2A)     // Higher elevation / hover states

// Terminal Text Colors
val TerminalTextPrimary = Color(0xFFF1ECEC)    // Primary text
val TerminalTextSecondary = Color(0xFFDAD9D9)  // Secondary text
val TerminalTextMuted = Color(0xFF8E8B8B)      // Muted/placeholder text
val TerminalTextDim = Color(0xFF5A5858)        // Very dim text

// Terminal Status Colors (softer terminal-style)
val TerminalSuccess = Color(0xFF7DB87D)        // Success green
val TerminalWarning = Color(0xFFD2C36B)        // Warning yellow
val TerminalError = Color(0xFFD27B7B)          // Error red
val TerminalInfo = Color(0xFF6B9BD2)           // Info blue

// Terminal Accent Colors
val TerminalAccent = Color(0xFF6B9BD2)         // Primary accent (info blue)
val TerminalAccentMuted = Color(0xFF4A7AAF)    // Muted accent for pressed states
val TerminalAccentBright = Color(0xFF8BB8E8)   // Brighter accent for highlights

// Terminal Border Colors
val TerminalBorder = Color(0xFF3A3737)         // Standard border
val TerminalBorderFocus = Color(0xFF5A5858)    // Focused border

// Cursor Color
val TerminalCursor = Color(0xFFF1ECEC)         // Blinking cursor color

// Agent/Category Colors (for visual distinction)
val TerminalShell = Color(0xFF00C853)          // Terminal green for shell
val TerminalPurple = Color(0xFFB08CD2)         // Soft purple
val TerminalOrange = Color(0xFFD2A66B)         // Soft orange

// Syntax Highlighting (for code/logs if needed)
val SyntaxKeyword = Color(0xFFCC7832)          // Orange
val SyntaxString = Color(0xFF6A8759)           // Green
val SyntaxComment = Color(0xFF808080)          // Gray
val SyntaxFunction = Color(0xFFFFC66D)         // Yellow
val SyntaxNumber = Color(0xFF6897BB)           // Blue
