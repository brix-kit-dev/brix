/* @vitest-environment jsdom */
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
import { nativeUIAdapter } from './adapter';

/** What the adapter does not keep. The list only gets shorter: a case that passes has to leave it. */
const KNOWN_GAPS = [
  "Breadcrumb: a screen reader's checks find nothing wrong",
  "FormItem: a screen reader's checks find nothing wrong",
  "List: a screen reader's checks find nothing wrong",
  "ListItem: a screen reader's checks find nothing wrong",
  "Progress: a screen reader's checks find nothing wrong",
  "Switch: a screen reader's checks find nothing wrong",
  'TabPane: takes a class name and a style',
  'Input: has as many lines as asked for',
  'Select: gives the value of the option as it is, a number stays one',
  'Select: keeps a choice by itself when the page gives no value',
  'Select: filters its options by what is typed when it is searchable',
  'Checkbox: its test id is on the box itself',
  'RadioGroup: one of its options is chosen, and the browser knows they belong together',
  'RadioGroup: takes Radio components as its content',
  'Form: disables everything inside when it is disabled',
  'FormItem: its label names the field inside, and its helper text describes it',
  'FormItem: draws the field alone without a style of its own',
  'FormItem: shows its tooltip beside the label',
  'Modal: closes by a press beside it, not by a drag that only ends there',
  'Modal: has the focus itself when what had it in there is gone',
  'Drawer: has the focus itself when what had it in there is gone',
  'Drawer: its test id is on the dialog itself',
  'Drawer: two at once have a name each',
  'Drawer: takes the focus, keeps it and gives it back',
  'Drawer: Escape closes only the one on top',
  'Drawer: the page below does not scroll meanwhile',
  'Modal: its own buttons confirm and cancel',
  'Modal: tells once that it has opened and once that it has closed',
  'Drawer: tells when it has opened and when it has closed',
  'Popconfirm: Escape cancels it, and the focus is where it was',
  'Popover: one for the mouse opens by a press, too, as a finger has nothing else, and closes by a press elsewhere',
  'Popover: opens by a click, tells the page, and closes by Escape',
  'Tooltip: shows at the focus, describes its element and goes with the focus',
  'Tooltip: says nothing while it is disabled',
  'message: is read out, an error at once',
  'Table: sorts up, down and not at all, and tells a screen reader which',
  'Table: says that there is nothing, and only when it is not loading',
  'Table: each box that chooses a row has a name',
  'List: is a list of items, and one that can be pressed can be reached',
  'Alert: has no close button and no icon unless the page wants them',
  'Spin: says that something loads, and shows its content when it is done',
  'Spin: waits for its delay before it shows',
  'Typography: a heading is one of its level, and the page may choose another element',
  'Divider: is a separator and shows the text in it',
  'Icon: has a name for a screen reader only when the page gives one',
  'Card: one that can be pressed can be pressed with the keyboard',
  'Menu: tells a screen reader where the user is',
  'Menu: opens and closes a group and tells whether it is open',
  'Tabs: show one panel, which is named by its tab, also beside other tabs',
  'Tabs: show what the page says and tell each press',
  'Tabs: the arrow keys lead to the next tab, and only one is in the order of the Tab key',
  'Tabs: takes TabPane components as its content',
  'Tabs: has something on either side of its bar, or on one only',
  'Tabs: one that can be edited adds and removes by named buttons',
  'Breadcrumb: shows the way as links, and where the user is',
  'Pagination: ends where there is nothing more, and is quiet when it is disabled',
  'Steps: tells which step this is, and leads to another when it may',
  'Collapse: a panel opens and closes, and tells whether it is open',
  'Collapse: takes CollapsePanel components as its content',
  'Select: one that is searchable keeps the text typed and the choice when the page brings other options',
  'RadioGroup: drawn as buttons it keeps the choice by itself and tells it as text, as radios do',
  'FormItem: names any kind of field, and tells a screen reader that its value is wrong',
  'Icon: has a picture of its own for each name that the platform uses',
  'Tabs: another one opens when the one that was open is closed',
];

testUIAdapter('The native adapter', { adapter: nativeUIAdapter, knownGaps: KNOWN_GAPS });
