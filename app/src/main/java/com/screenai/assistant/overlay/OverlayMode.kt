package com.screenai.assistant.overlay

/**
 * The one floating surface that is active at a time. Opening a surface parks the others, so two translucent windows
 * never sit on top of each other.
 *  BUBBLE         – only the docked spine / bubble is showing
 *  GRID           – the Command Deck or the classic popup grid
 *  MINI_WORKSPACE – the 290x340dp chat + quick-tool card
 *  DIAL           – the Fluid Watch Dial
 *  HIDDEN         – everything is out of the way (screenshot, lock)
 */
enum class OverlayMode { BUBBLE, GRID, MINI_WORKSPACE, DIAL, HIDDEN }
