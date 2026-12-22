/*
 * Copyright 2026 The PhoneAgent Authors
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

package com.google.ai.edge.gallery.phoneagent.downloads

import java.io.File

/**
 * The folder upstream's ModelStorageMigrator may empty into internal storage, or null for none.
 *
 * Models live in [external] storage except on a few Pixel builds. When external storage isn't ready
 * for a moment, internal storage stands in for it; without this check all models would then be moved
 * there, and the next start would look for them in external storage again. [chosenNow] is the models
 * folder the app would pick at the moment of the move.
 */
fun legacyModelsDir(external: File?, chosenNow: File): File? = external?.takeIf { it != chosenNow }
