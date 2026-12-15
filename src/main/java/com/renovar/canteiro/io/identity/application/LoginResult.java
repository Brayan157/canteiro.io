package com.renovar.canteiro.io.identity.application;

public sealed interface LoginResult permits AuthenticationTokens, MfaChallengeResponse {}
