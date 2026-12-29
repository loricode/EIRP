package com.eirp.operations.application;

/** Persona que toma la decisión. El identificador no cambia aunque cambie el nombre. */
public record Operator(String id, String name) {}
