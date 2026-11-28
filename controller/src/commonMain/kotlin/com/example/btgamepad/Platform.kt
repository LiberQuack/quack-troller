package com.example.btgamepad

import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

private const val ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

fun randomId(length: Int): String = (1..length).map { ID_CHARS[Random.nextInt(ID_CHARS.length)] }.joinToString("")
