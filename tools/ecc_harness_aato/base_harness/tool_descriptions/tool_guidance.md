# Tool Guidance
- Minimize LLM turns: when two actions target visible elements on the current screen (e.g. tap a button and scroll a list, or tap a field and type), execute them in ONE chained `sh` command ending with `--snap`.
- For pure-Canvas or unlabeled visual targets with no matching `@eN` element, take ONE `phone screenshot`, then tap with normalized `0..1000` coords plus `--snap` (`phone tap x y --snap`).
- Once `--snap` confirms all requested actions succeeded, call `done(title, body)` immediately without extra verification calls.
