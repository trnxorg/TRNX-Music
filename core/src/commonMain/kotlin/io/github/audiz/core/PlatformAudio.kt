package io.github.audiz.core

/** AVPlayer на iOS не должен получать WebM/Ogg под видом MP3. */
internal expect val platformRequiresMp4Audio: Boolean
