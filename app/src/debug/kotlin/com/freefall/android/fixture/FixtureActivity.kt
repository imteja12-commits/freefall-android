/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.fixture

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Small self-contained fixture app activity (debug/test builds only) used to verify element
 * extraction, password field redaction, node actions, and safety gate confirmations.
 */
class FixtureActivity : Activity() {

    lateinit var statusLabel: TextView
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }

        statusLabel = TextView(this).apply {
            text = "Fixture Ready"
            textSize = 18f
        }

        val searchBox = EditText(this).apply {
            hint = "Search contacts"
            id = 1001
        }

        val passwordBox = EditText(this).apply {
            hint = "Secret PIN"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText("123456")
            id = 1002
        }

        val nextBtn = Button(this).apply {
            text = "Next"
            setOnClickListener {
                val query = searchBox.text?.toString().orEmpty()
                statusLabel.text = if (query.isBlank()) "Clicked Next" else "Results for $query"
            }
        }

        val sendBtn = Button(this).apply {
            text = "Send"
            setOnClickListener { statusLabel.text = "Sent message" }
        }

        val deleteBtn = Button(this).apply {
            text = "Delete"
            setOnClickListener { statusLabel.text = "Deleted item" }
        }

        val payBtn = Button(this).apply {
            text = "Pay \$9.99"
            setOnClickListener { statusLabel.text = "Paid" }
        }

        val listLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        repeat(15) { i ->
            listLayout.addView(
                TextView(this).apply {
                    text = "Row item ${i + 1}"
                    setPadding(8, 16, 8, 16)
                },
            )
        }
        val scroll = ScrollView(this).apply {
            addView(listLayout)
        }

        root.addView(statusLabel)
        root.addView(searchBox)
        root.addView(passwordBox)
        root.addView(nextBtn)
        root.addView(sendBtn)
        root.addView(deleteBtn)
        root.addView(payBtn)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 400))

        setContentView(root)
    }
}
