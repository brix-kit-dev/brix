# The contract tests of `UIAdapter`

Pages take their components from `useUI()` and never see the library behind them. What they may rely on is the contract
`UIAdapter` of `@brix-sdk/runtime-sdk-api-web`. These tests are that contract in a form that runs: an adapter that passes
them can take the place of another one without a change to a page.

```ts
// @vitest-environment jsdom
import { testUIAdapter } from '@brix-sdk/ui-adapter-contract-tests';
import { myUIAdapter } from './adapter';

testUIAdapter('My adapter', { adapter: myUIAdapter });
```

- Every component of the contract is drawn once: it has its test id, takes a class name and a style, and axe finds
  nothing wrong with it for a screen reader. A new member of the contract without a specimen does not compile.
- The other cases are what a page or a user relies on: the focus in a dialog, Escape, the label of an input, the value a
  selection gives. A case finds its elements by role, name and test id, never by what one library draws.
- `knownGaps` lists the cases an adapter does not pass yet. They run all the same and have to fail, so a gap that is
  closed has to leave the list. An adapter for production has none.

A case asks only for what the contract's comments or the
[WAI-ARIA Authoring Practices](https://www.w3.org/WAI/ARIA/apg/) promise. An adapter whose library does it another way is
no reason to change a case; a promise nobody can keep is a reason to change the contract.

The package is private: it is for the adapters of this repository.
