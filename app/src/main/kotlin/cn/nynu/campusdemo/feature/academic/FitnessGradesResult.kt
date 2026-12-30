package cn.nynu.campusdemo.feature.academic

import cn.nynu.campusdemo.feature.timetable.LoginState

internal fun fitnessCampusReadBlock(login: LoginState, schoolSync: Boolean): FitnessResult.Failure? =
    when (login) {
        LoginState.SignedIn -> if (schoolSync) FitnessResult.Failure.SchoolSync else null
        LoginState.Expired, LoginState.SignedOut -> FitnessResult.Failure.CampusLogin
        LoginState.ReadFailure, LoginState.Restoring -> FitnessResult.Failure.Unavailable
    }
