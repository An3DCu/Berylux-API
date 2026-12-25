package com.anadcurukovic.berylux.api.web

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity

/** What Google sign-in can turn away, in the same shape as every other problem. */
object GoogleProblems {
    /** The token isn't good, was used before, or is another person's. It doesn't say which. */
    fun signInAgain(): ResponseEntity<ProblemDetail> =
        Problems.answer(HttpStatus.UNAUTHORIZED, "Sign in with Google again")

    /** Said only to someone Google has just confirmed has this email. */
    fun emailHasPassword(): ResponseEntity<ProblemDetail> =
        emailRefused("This email signs in with a password", "has_password")

    fun emailTaken(): ResponseEntity<ProblemDetail> = emailRefused("This email can't be used", "taken")

    // The code tells the app which of the two lines to show.
    private fun emailRefused(title: String, code: String) =
        Problems.answer(HttpStatus.CONFLICT, title).also { it.body?.setProperty("problems", mapOf("email" to code)) }
}
