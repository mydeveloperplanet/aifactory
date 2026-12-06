I want to create a small AI factory.

The workflow should be as follows:
1. Specs in markdown are the input
2. via the CLI I must be able to start the factory and it should wait for an initial request
3. the first request will be something like: create a development plan for the specs in this repository located in file ...
4. the AI factory should create a plan in a markdown file
5. I must approve the plan or I give comments on the plan, in the latter, the factory should update the plan accordingly. This loop continues until I approve the plan.
6. Then the factory should start implementing the plan.
7. Again, just like bullet 5, I give comments or I approve. If comments are given, the implementing loop continues.
8. After this, the factory should review the implementation, check whether it fulfills the requirements.
9. Again, just like bullets 5 and 7, I comment or I approve. If comments are given, the review loop fixes the comments, reviews again and continues the loop.

Design Constraints
1. Spring Boot 4.2.0 must be used
2. ~~Spring AI must be used for creating the orchestrator of the factory~~ — superseded, see docs/adr/0001-drop-spring-ai.md. OpenCode owns both the agent runtime and model access; the orchestrator is a plain Java state machine.
3. OpenCode 2.4.5 must be used, it runs as server
4. No writes to the user's home directory; all changes and artifacts stay inside the target repository and its per-run worktree.
