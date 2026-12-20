/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
/**
 * Events on their way to their subscribers: a subscription's consumers and retries, the delivery to a handler in its
 * owner's unit of work, and the payload's codec, schema and limit (root BRX-RS-MESSAGE-025).
 *
 * @since 3.0.0
 */
package io.runtime.orchestrator.event;
