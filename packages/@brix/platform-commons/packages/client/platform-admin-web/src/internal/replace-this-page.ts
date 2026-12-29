/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** Full-page navigation in this page's place: the next page starts anew, and "back" does not return here. */
export function replaceThisPage(url: string): void {
  window.location.replace(url);
}
