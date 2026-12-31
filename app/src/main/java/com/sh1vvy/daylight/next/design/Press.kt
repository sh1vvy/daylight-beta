// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.launch

/** No ripples: used as LocalIndication so nothing paints a ripple by default. */
internal object QuietPress : IndicationNodeFactory {
  override fun create(interactionSource: InteractionSource): DelegatableNode =
    object : Modifier.Node() {}

  override fun equals(other: Any?) = other === this

  override fun hashCode() = javaClass.hashCode()
}

/**
 * The Daylight press: content draws at 0.94 while held and springs back. Only drawing scales, so
 * the touch target and layout never move.
 */
object PressIndication : IndicationNodeFactory {
  override fun create(interactionSource: InteractionSource): DelegatableNode =
    PressNode(interactionSource)

  override fun equals(other: Any?) = other === this

  override fun hashCode() = javaClass.hashCode()
}

private class PressNode(private val source: InteractionSource) :
  Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
  private val scale = Animatable(1f)

  override fun onAttach() {
    coroutineScope.launch {
      val held = mutableListOf<PressInteraction.Press>()
      source.interactions.collect { interaction ->
        when (interaction) {
          is PressInteraction.Press -> held += interaction
          is PressInteraction.Release -> held -= interaction.press
          is PressInteraction.Cancel -> held -= interaction.press
          else -> return@collect
        }
        val target = if (held.isEmpty()) 1f else Motion.PressScale
        val reduced = currentValueOf(LocalReducedMotion)
        launch {
          if (reduced) scale.snapTo(target)
          else scale.animateTo(target, Motion.press()) { invalidateDraw() }
          invalidateDraw()
        }
      }
    }
  }

  override fun ContentDrawScope.draw() {
    val s = scale.value
    if (s == 1f) drawContent() else scale(s) { this@draw.drawContent() }
  }
}

/**
 * Whether the page a tap target sits on is still the page you're on. A page animating away (just
 * closed, still shrinking back into its tile) is not, and its taps go nowhere: a quick tap after
 * closing a playlist must never start one of its songs.
 */
val LocalPageActive = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Boolean>> { androidx.compose.runtime.mutableStateOf(true) }

private object PageGate : androidx.compose.ui.node.ModifierNodeElement<PageGateNode>() {
  override fun create() = PageGateNode()
  override fun update(node: PageGateNode) {}
  override fun hashCode() = 0
  override fun equals(other: Any?) = other === this
}

/** Ahead of the clickable: on a page that's leaving, it takes the touch before the click can. */
private class PageGateNode :
  Modifier.Node(), androidx.compose.ui.node.PointerInputModifierNode, CompositionLocalConsumerModifierNode {
  override fun onPointerEvent(pointerEvent: androidx.compose.ui.input.pointer.PointerEvent, pass: androidx.compose.ui.input.pointer.PointerEventPass, bounds: androidx.compose.ui.unit.IntSize) {
    if (pass == androidx.compose.ui.input.pointer.PointerEventPass.Initial && !currentValueOf(LocalPageActive).value)
      pointerEvent.changes.forEach { it.consume() }
  }
  override fun onCancelPointerInput() {}
}

/** Clickable with the Daylight press and no ripple. */
fun Modifier.pressable(
  enabled: Boolean = true,
  onClickLabel: String? = null,
  role: Role? = Role.Button,
  onLongClickLabel: String? = null,
  onLongClick: (() -> Unit)? = null,
  onClick: () -> Unit,
): Modifier =
  this.then(PageGate).then(
    if (onLongClick == null)
      Modifier.clickable(
        interactionSource = null,
        indication = PressIndication,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
      )
    else
      Modifier.combinedClickable(
        interactionSource = null,
        indication = PressIndication,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onLongClickLabel = onLongClickLabel,
        onLongClick = onLongClick,
        onClick = onClick,
      )
  )

/**
 * For content swapped in place (a chip's view, a section): while it animates away, its taps go
 * nowhere, as on a page leaving (see [LocalPageActive]). A tap landing in a gap of the view
 * arriving must never reach the one fading out beneath it.
 */
@androidx.compose.runtime.Composable
fun androidx.compose.animation.AnimatedVisibilityScope.ActiveWhileShown(content: @androidx.compose.runtime.Composable () -> Unit) {
  val outer = LocalPageActive.current
  val active = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
  active.value = outer.value && transition.targetState != androidx.compose.animation.EnterExitState.PostExit
  androidx.compose.runtime.CompositionLocalProvider(LocalPageActive provides active, content = content)
}

/**
 * For a Material button kept as it is: the leaving-page gate ahead of its click and the Daylight
 * press, driven by the [source] handed to the button as its interaction source.
 */
fun Modifier.pressGate(source: InteractionSource): Modifier =
  this.then(PageGate).indication(source, PressIndication)

/** The interaction source a [pressGate]d Material button shares with its press. */
@androidx.compose.runtime.Composable
fun rememberPress() = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }

/** The leaving-page gate alone, ahead of a hand-written tap or drag detector. */
fun Modifier.pageGate(): Modifier = this.then(PageGate)
