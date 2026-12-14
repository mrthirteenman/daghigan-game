package com.mrthirteen.daghigan

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

/**
 * «دقیقاً» — hold the button for exactly the target time, with no timer
 * visible while holding. Release as close to the target as you can.
 *
 * Modes: classic (levels, distractions from level 3), reverse (timer
 * shows, then hides; tap when the target has elapsed), two-player on
 * one phone (same target, closer player wins the round).
 *
 * Special rule: every 13 correct guesses (released within ±0.10 s of
 * the target) unlocks one «مرحله خفن» — a 13-second hold with heavy
 * distractions and 5× points — then the counter resets to 0.
 */
class MainActivity : Activity() {

    private enum class Mode { CLASSIC, REVERSE, TWO_PLAYER }
    private enum class State { IDLE, HOLDING, RESULT }

    private lateinit var root: View
    private lateinit var sectionHome: View
    private lateinit var sectionGame: View
    private lateinit var sectionGuide: View
    private lateinit var sectionContact: View

    /** -1 = home menu, 0 = بازی, 1 = راهنما, 2 = ارتباط با ما. */
    private var currentSection = -1
    private lateinit var instagramButton: Button
    private lateinit var statsView: TextView
    private lateinit var counterView: TextView
    private lateinit var bannerView: TextView
    private lateinit var targetView: TextView
    private lateinit var instructionView: TextView
    private lateinit var timerView: TextView
    private lateinit var resultView: TextView
    private lateinit var holdButton: Button
    private lateinit var nextButton: Button
    private lateinit var modeClassic: Button
    private lateinit var modeReverse: Button
    private lateinit var modeTwo: Button

    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null

    private var mode = Mode.CLASSIC
    private var state = State.IDLE
    private var targetMs = 5000L
    private var startAt = 0L
    private var specialRound = false

    // Two-player turn state.
    private var twoPlayerTurn = 1
    private var player1ErrorMs = -1L
    private var player1Points = 0
    private var player2Points = 0

    // Persisted progress.
    private var level = 1
    private var totalScore = 0
    private var bestRound = 0
    private var correctCount = 0
    private var pendingSpecial = false

    private val levelTargets = longArrayOf(
        5000, 3000, 4000, 3700, 6000, 2500, 8200, 900,
        5500, 7300, 4400, 9000, 1800, 6600, 10000, 2200
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        statsView = findViewById(R.id.stats)
        counterView = findViewById(R.id.correct_counter)
        bannerView = findViewById(R.id.banner)
        targetView = findViewById(R.id.target)
        instructionView = findViewById(R.id.instruction)
        timerView = findViewById(R.id.timer)
        resultView = findViewById(R.id.result)
        holdButton = findViewById(R.id.hold_button)
        nextButton = findViewById(R.id.next_button)
        modeClassic = findViewById(R.id.mode_classic)
        modeReverse = findViewById(R.id.mode_reverse)
        modeTwo = findViewById(R.id.mode_two)
        sectionHome = findViewById(R.id.section_home)
        sectionGame = findViewById(R.id.section_game)
        sectionGuide = findViewById(R.id.section_guide)
        sectionContact = findViewById(R.id.section_contact)
        instagramButton = findViewById(R.id.instagram_button)

        loadProgress()
        tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)

        modeClassic.setOnClickListener { setMode(Mode.CLASSIC) }
        modeReverse.setOnClickListener { setMode(Mode.REVERSE) }
        modeTwo.setOnClickListener { setMode(Mode.TWO_PLAYER) }
        nextButton.setOnClickListener { newRound() }
        findViewById<Button>(R.id.menu_game).setOnClickListener { showSection(0) }
        findViewById<Button>(R.id.menu_guide).setOnClickListener { showSection(1) }
        findViewById<Button>(R.id.menu_contact).setOnClickListener { showSection(2) }
        findViewById<Button>(R.id.back_from_game).setOnClickListener { showSection(-1) }
        findViewById<Button>(R.id.back_from_guide).setOnClickListener { showSection(-1) }
        findViewById<Button>(R.id.back_from_contact).setOnClickListener { showSection(-1) }
        instagramButton.setOnClickListener {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://instagram.com/armin13amiri"))
            )
        }

        holdButton.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    onPressDown()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    onRelease()
                    true
                }
                else -> false
            }
        }

        // Land on the home menu; the game is prepared behind it.
        showSection(-1)
        setMode(Mode.CLASSIC)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentSection != -1) {
            showSection(-1)
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tone?.release()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Round flow
    // ------------------------------------------------------------------

    /** Home menu first: -1 = منو, 0 = بازی, 1 = راهنما, 2 = ارتباط با ما. */
    private fun showSection(index: Int) {
        currentSection = index
        sectionHome.visibility = if (index == -1) View.VISIBLE else View.GONE
        sectionGame.visibility = if (index == 0) View.VISIBLE else View.GONE
        sectionGuide.visibility = if (index == 1) View.VISIBLE else View.GONE
        sectionContact.visibility = if (index == 2) View.VISIBLE else View.GONE
    }

    private fun setMode(newMode: Mode) {
        mode = newMode
        twoPlayerTurn = 1
        player1ErrorMs = -1L
        highlightModeButtons()
        newRound()
    }

    private fun highlightModeButtons() {
        val buttons = listOf(
            modeClassic to Mode.CLASSIC,
            modeReverse to Mode.REVERSE,
            modeTwo to Mode.TWO_PLAYER
        )
        for ((button, buttonMode) in buttons) {
            if (mode == buttonMode) {
                button.setBackgroundResource(R.drawable.chip_selected)
                button.setTextColor(Color.parseColor("#3E2723"))
            } else {
                button.setBackgroundResource(R.drawable.chip_unselected)
                button.setTextColor(Color.WHITE)
            }
        }
    }

    private fun newRound() {
        handler.removeCallbacksAndMessages(null)
        state = State.IDLE
        root.setBackgroundResource(R.drawable.bg_gradient)
        resultView.text = "نتیجه‌ت اینجا دیده میشه"
        resultView.visibility = View.VISIBLE
        timerView.visibility = View.GONE
        nextButton.visibility = View.VISIBLE

        specialRound = pendingSpecial
        if (specialRound) {
            pendingSpecial = false
            targetMs = SPECIAL_TARGET_MS
            bannerView.text = "⭐ مرحله خفن ⭐"
            bannerView.visibility = View.VISIBLE
        } else {
            // INVISIBLE (not GONE) keeps the fixed-height target block stable.
            bannerView.visibility = View.INVISIBLE
            targetMs = when (mode) {
                Mode.CLASSIC -> targetForLevel(level)
                Mode.REVERSE -> levelTargets[Random.nextInt(levelTargets.size)]
                Mode.TWO_PLAYER -> if (twoPlayerTurn == 1) {
                    levelTargets[Random.nextInt(levelTargets.size)]
                } else {
                    targetMs // same target for player 2
                }
            }
        }

        targetView.text = "هدف: ${faSeconds(targetMs)} ثانیه"
        instructionView.text = when {
            specialRound ->
                "سیزده ثانیه نگه دار؛ حواس‌پرت‌کن‌ها میان، گول نخور!"
            mode == Mode.REVERSE ->
                "بزن تا تایمر راه بیفته؛ وقتی قایم شد، سر وقت هدف بزن."
            mode == Mode.TWO_PLAYER ->
                "بازیکن ${fa(twoPlayerTurn)}: دکمه رو نگه دار و سر ${faSeconds(targetMs)} ثانیه ولش کن."
            level >= 3 ->
                "دکمه رو نگه دار و سر ${faSeconds(targetMs)} ثانیه ولش کن — حواس‌پرت‌کن‌ها میان!"
            else ->
                "دکمه رو نگه دار و سر ${faSeconds(targetMs)} ثانیه ولش کن."
        }
        holdButton.text = if (mode == Mode.REVERSE) "شروع" else "نگه دار"
        holdButton.isEnabled = true
        updateStats()
    }

    private fun targetForLevel(lvl: Int): Long {
        val base = levelTargets[(lvl - 1) % levelTargets.size]
        if (lvl <= levelTargets.size) return base
        // Beyond the table: jitter the target so it stays unpredictable.
        val jitter = Random.nextLong(-700, 701)
        return max(700L, base + jitter)
    }

    private fun onPressDown() {
        when {
            state == State.IDLE && mode == Mode.REVERSE -> startReverse()
            state == State.IDLE -> startHold()
            state == State.HOLDING && mode == Mode.REVERSE -> finishReverse()
        }
    }

    private fun onRelease() {
        if (state == State.HOLDING && mode != Mode.REVERSE) {
            finishHold()
        }
    }

    private fun startHold() {
        state = State.HOLDING
        startAt = SystemClock.elapsedRealtime()
        holdButton.text = "…"
        resultView.text = "در حال شمردن…"
        resultView.visibility = View.VISIBLE
        if (specialRound || (mode == Mode.CLASSIC && level >= 3)) {
            scheduleDistraction()
        }
    }

    private fun finishHold() {
        val heldMs = SystemClock.elapsedRealtime() - startAt
        handler.removeCallbacksAndMessages(null)
        root.setBackgroundResource(R.drawable.bg_gradient)
        judge(heldMs)
    }

    private fun startReverse() {
        state = State.HOLDING
        startAt = SystemClock.elapsedRealtime()
        holdButton.text = "بزن!"
        resultView.text = "در حال شمردن…"
        resultView.visibility = View.VISIBLE
        timerView.visibility = View.VISIBLE
        val visibleForMs = max(600L, minOf(1500L, targetMs * 2 / 5))
        val tick = object : Runnable {
            override fun run() {
                val elapsed = SystemClock.elapsedRealtime() - startAt
                if (state != State.HOLDING) return
                timerView.text = if (elapsed <= visibleForMs) {
                    faSeconds(elapsed)
                } else {
                    "؟؟؟"
                }
                handler.postDelayed(this, 50)
            }
        }
        handler.post(tick)
    }

    private fun finishReverse() {
        val elapsedMs = SystemClock.elapsedRealtime() - startAt
        handler.removeCallbacksAndMessages(null)
        timerView.visibility = View.GONE
        judge(elapsedMs)
    }

    // ------------------------------------------------------------------
    // Scoring and the 13-correct rule
    // ------------------------------------------------------------------

    private fun judge(actualMs: Long) {
        state = State.RESULT
        holdButton.isEnabled = false
        holdButton.text = "دقیقاً؟"

        val errorMs = abs(actualMs - targetMs)
        val tolerance = if (specialRound) SPECIAL_TOLERANCE_MS else TOLERANCE_MS
        val correct = errorMs <= tolerance
        var points = max(0, 1000 - errorMs.toInt())
        if (specialRound) points *= 5

        totalScore += points
        if (points > bestRound) bestRound = points

        val verdict = when {
            errorMs == 0L -> "دقیقاً سر ثانیه! 🎯"
            correct -> "آفرین، حدس درست! ✅"
            errorMs <= 300 -> "خیلی نزدیک بودی!"
            actualMs < targetMs -> "زود ولش کردی."
            else -> "دیر ولش کردی."
        }

        var extra = ""
        if (!specialRound) {
            if (correct) {
                correctCount++
                if (mode == Mode.CLASSIC) level++
                if (correctCount >= CORRECT_FOR_SPECIAL) {
                    correctCount = 0
                    pendingSpecial = true
                    extra = "\n⭐ سیزده حدس درست شد! مرحله بعد: مرحله خفن ⭐"
                }
            }
        } else if (correct) {
            extra = "\n🏆 مرحله خفن رو ترکوندی!"
        }

        resultView.text =
            "$verdict\nزمان تو: ${faSeconds(actualMs)} ثانیه  •  خطا: ${fa(errorMs)} میلی‌ثانیه" +
                "\nامتیاز این دور: ${fa(points)}  •  بهترین رکورد: ${fa(bestRound)}" + extra

        if (mode == Mode.TWO_PLAYER && !specialRound) {
            if (twoPlayerTurn == 1) {
                player1ErrorMs = errorMs
                twoPlayerTurn = 2
                resultView.text = resultView.text.toString() +
                    "\nحالا نوبت بازیکن ۲ — «بازی جدید» رو بزن."
            } else {
                val winner = when {
                    errorMs < player1ErrorMs -> "بازیکن ۲ برد! 🏆"
                    errorMs > player1ErrorMs -> "بازیکن ۱ برد! 🏆"
                    else -> "مساوی شد! 🤝"
                }
                if (errorMs < player1ErrorMs) player2Points++
                if (errorMs > player1ErrorMs) player1Points++
                resultView.text = resultView.text.toString() +
                    "\nخطای بازیکن ۱: ${fa(player1ErrorMs)} میلی‌ثانیه  •  $winner" +
                    "  •  بردها: بازیکن ۱ ${fa(player1Points)} — بازیکن ۲ ${fa(player2Points)}"
                twoPlayerTurn = 1
                player1ErrorMs = -1L
            }
        }

        saveProgress()
        updateStats()
        resultView.visibility = View.VISIBLE
        nextButton.visibility = View.VISIBLE
        vibrate(if (correct) 120 else 60)
    }

    // ------------------------------------------------------------------
    // Distractions
    // ------------------------------------------------------------------

    private fun scheduleDistraction() {
        val delay = if (specialRound) {
            Random.nextLong(500, 1300)
        } else {
            Random.nextLong(800, 2000)
        }
        handler.postDelayed({
            if (state != State.HOLDING) return@postDelayed
            when (Random.nextInt(4)) {
                0 -> {
                    root.setBackgroundColor(Color.parseColor("#FFD54F"))
                    handler.postDelayed(
                        { root.setBackgroundResource(R.drawable.bg_gradient) }, 160
                    )
                }
                1 -> tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
                2 -> vibrate(70)
                else -> {
                    instructionView.text = DISTRACTION_TEXTS.random()
                    handler.postDelayed(
                        { instructionView.text = "تمرکز کن…" }, 700
                    )
                }
            }
            scheduleDistraction()
        }, delay)
    }

    private fun vibrate(ms: Long) {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        vibrator.vibrate(
            VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
        )
    }

    // ------------------------------------------------------------------
    // Progress + formatting
    // ------------------------------------------------------------------

    private fun updateStats() {
        statsView.text =
            "مرحله ${fa(level)}  •  امتیاز کل: ${fa(totalScore)}  •  بهترین: ${fa(bestRound)}"
        counterView.text = if (pendingSpecial) {
            "⭐ مرحله خفن آماده‌ست!"
        } else {
            "حدس درست: ${fa(correctCount)} از ۱۳"
        }
    }

    private fun loadProgress() {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        level = prefs.getInt(KEY_LEVEL, 1)
        totalScore = prefs.getInt(KEY_TOTAL, 0)
        bestRound = prefs.getInt(KEY_BEST, 0)
        correctCount = prefs.getInt(KEY_CORRECT, 0)
        pendingSpecial = prefs.getBoolean(KEY_PENDING_SPECIAL, false)
    }

    private fun saveProgress() {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_LEVEL, level)
            .putInt(KEY_TOTAL, totalScore)
            .putInt(KEY_BEST, bestRound)
            .putInt(KEY_CORRECT, correctCount)
            .putBoolean(KEY_PENDING_SPECIAL, pendingSpecial)
            .apply()
    }

    /** Persian digits for an integer. */
    private fun fa(value: Number): String =
        value.toString().map { c ->
            if (c in '0'..'9') "۰۱۲۳۴۵۶۷۸۹"[c - '0'] else c
        }.joinToString("")

    /** Milliseconds as Persian seconds with one decimal, e.g. ۳٫۷ */
    private fun faSeconds(ms: Long): String {
        val whole = ms / 1000
        val tenth = (ms % 1000) / 100
        return if (tenth == 0L) {
            fa(whole)
        } else {
            "${fa(whole)}٫${fa(tenth)}"
        }
    }

    companion object {
        private const val PREFS = "daghigan"
        private const val KEY_LEVEL = "level"
        private const val KEY_TOTAL = "total_score"
        private const val KEY_BEST = "best_round"
        private const val KEY_CORRECT = "correct_count"
        private const val KEY_PENDING_SPECIAL = "pending_special"

        /** A guess counts as correct within ±0.10 s of the target. */
        private const val TOLERANCE_MS = 100L

        /** Every 13 correct guesses unlocks the special stage. */
        private const val CORRECT_FOR_SPECIAL = 13
        private const val SPECIAL_TARGET_MS = 13_000L
        private const val SPECIAL_TOLERANCE_MS = 130L

        private val DISTRACTION_TEXTS = listOf(
            "بوووم! 💥", "الان ولش کن!", "دیر شد!", "زود بود!", "یه ثانیه دیگه…"
        )
    }
}
