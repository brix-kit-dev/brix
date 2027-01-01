/**
 * Copyright 2026 Brix Platform Authors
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
import { testUIAdapter } from '@brix-sdk/ui-adapter-contract-tests';
import { muiUIAdapter } from '../adapter';

/** What the adapter does not keep yet. The list only gets shorter: a case that passes has to leave it. */
const KNOWN_GAPS = [
  'Alert: its test id is on one element',
  'Breadcrumb: its test id is on one element',
  'Collapse: its test id is on one element',
  'CollapsePanel: takes a class name and a style',
  "Drawer: a screen reader's checks find nothing wrong",
  'Drawer: its test id is on one element',
  "FormItem: a screen reader's checks find nothing wrong",
  "Menu: a screen reader's checks find nothing wrong",
  "Pagination: a screen reader's checks find nothing wrong",
  'Paper: its test id is on one element',
  'Popover: its test id is on one element',
  "Progress: a screen reader's checks find nothing wrong",
  'Progress: its test id is on one element',
  "Spin: a screen reader's checks find nothing wrong",
  'Spin: its test id is on one element',
  'Stack: its test id is on one element',
  'Switch: its test id is on one element',
  'TabPane: takes a class name and a style',
  'Tabs: its test id is on one element',
  'Typography: its test id is on one element',
  'Select: is found by its label, also beside another of the same label',
  'Select: its helper text describes it, and an error is told to a screen reader',
  'Select: shows the chosen option, also one whose value is 0',
  'Select: keeps a choice by itself when the page gives no value',
  'Select: a clear button takes the choice away',
  'Checkbox: tells a screen reader that only some are chosen',
  'Form: disables everything inside when it is disabled',
  'FormItem: its label names the field inside, and its helper text describes it',
  'FormItem: draws the field alone without a style of its own',
  'FormItem: shows its tooltip beside the label',
  'Tag: closes by a named button, which is not a press on the tag',
  'Drawer: is a dialog with its title as the name, and nothing while it is closed',
  'Drawer: two at once have a name each',
  'Drawer: takes the focus, keeps it and gives it back',
  'Drawer: does not close by Escape or beside it when the page forbids it',
  'Drawer: closes by a press beside it, not by a drag that only ends there',
  'Modal: confirms once while it is loading, and keeps the name of the button',
  'Modal: tells once that it has opened and once that it has closed',
  'Drawer: tells when it has opened and when it has closed',
  'Popover: opens where the focus is, for somebody without a mouse',
  'Tooltip: shows at the focus, describes its element and goes with the focus',
  'message: closes by its named button or by the page',
  'Table: sorts up, down and not at all, and tells a screen reader which',
  'Table: the box for all rows tells that only some are chosen',
  'Table: each box that chooses a row has a name',
  'Progress: tells how far it is, drawn as a line or as a circle',
  'Typography: a heading is one of its level, and the page may choose another element',
  'Paper: is the element the page asks for, with its id',
  'Stack: draws a line between its content, not after it',
  'Icon: has a name for a screen reader only when the page gives one',
  'Menu: gives the entry that is pressed, and none that is hidden or disabled',
  'Menu: tells a screen reader where the user is',
  'Menu: opens and closes a group and tells whether it is open',
  'Menu: an entry has its name also when only the icons show',
  'MenuItem: is pressed once by a click, and not while it is disabled',
  'Tabs: show one panel, which is named by its tab, also beside other tabs',
  'Tabs: show what the page says and tell each press',
  'Tabs: takes TabPane components as its content',
  'Tabs: has something on either side of its bar, or on one only',
  'Tabs: one that can be edited adds and removes by named buttons',
  'Breadcrumb: shows the way as links, and where the user is',
  'Pagination: ends where there is nothing more, and is quiet when it is disabled',
  'Steps: tells which step this is, and leads to another when it may',
  'Collapse: keeps the content of a closed panel, or lets it go when the page says so',
  'Collapse: takes CollapsePanel components as its content',
];

testUIAdapter('The MUI adapter', { adapter: muiUIAdapter, knownGaps: KNOWN_GAPS });
