/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.page;

import java.util.List;

/**
 * Stand-in for the SDK's page of a list, under its real name.
 *
 * @param items the page's items
 * @param page the page, from 1
 * @param size the page's size
 * @param total how many items the list has
 * @param <T> item type
 */
public record Page<T>(List<T> items, int page, int size, long total) {
}
