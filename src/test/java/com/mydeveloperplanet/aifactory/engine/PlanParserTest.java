package com.mydeveloperplanet.aifactory.engine;

import java.util.List;

import com.mydeveloperplanet.aifactory.domain.Plan;
import com.mydeveloperplanet.aifactory.domain.RunRequest;
import com.mydeveloperplanet.aifactory.domain.Step;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlanParserTest {

	@Test
	void parsesTheAnchoredPlanShape() {
		Plan plan = PlanParser.parse("""
				# Plan: Add project management

				## Open questions
				- Q1: should archive be soft-delete or a status flag?

				## Steps
				### S1 — Project entity and migration
				- Acceptance: `Project` entity, Flyway migration `V12__project.sql`, repository test green
				- Files: `src/main/java/…/project/`, `src/main/resources/db/migration/`

				### S2 - REST endpoints
				- Acceptance: `POST/GET/PUT/DELETE /api/projects` with bean validation
				  and 404 semantics
				- Files: `src/main/java/…/project/web/`

				## Assumptions
				- single tenant
				""");

		assertThat(plan.title()).isEqualTo("Add project management");
		assertThat(plan.openQuestions()).containsExactly("Q1: should archive be soft-delete or a status flag?");
		assertThat(plan.steps()).hasSize(2);
		Step first = plan.steps().getFirst();
		assertThat(first.id()).isEqualTo("S1");
		assertThat(first.title()).isEqualTo("Project entity and migration");
		assertThat(first.acceptance()).contains("Flyway migration").contains("repository test green");
		assertThat(first.files()).containsExactly("src/main/java/…/project/", "src/main/resources/db/migration/");
		assertThat(plan.steps().get(1).title()).isEqualTo("REST endpoints");
		assertThat(plan.steps().get(1).acceptance()).contains("404 semantics");
		assertThat(plan.assumptions()).containsExactly("single tenant");
	}

	@Test
	void marksDroppedStepsAndKeepsTheirId() {
		Plan plan = PlanParser.parse("""
				# Plan: x
				## Open questions
				## Steps
				### S1 — one
				- Acceptance: one
				### ~~S2~~ (dropped)
				### S3 — three
				- Acceptance: three
				""");

		assertThat(plan.openQuestions()).isEmpty();
		assertThat(plan.steps()).extracting(Step::id).containsExactly("S1", "S2", "S3");
		assertThat(plan.steps().get(1).dropped()).isTrue();
		assertThat(plan.activeSteps()).extracting(Step::id).containsExactly("S1", "S3");
	}

	@Test
	void rejectsAStepWithoutAnAnchoredId() {
		assertThatThrownBy(() -> PlanParser.parse("""
				# Plan: x
				## Open questions
				## Steps
				### Project entity
				- Acceptance: something
				""")).isInstanceOf(PlanFormatException.class).hasMessageContaining("no anchored id");
	}

	@Test
	void rejectsDuplicateStepIds() {
		assertThatThrownBy(() -> PlanParser.parse("""
				# Plan: x
				## Open questions
				## Steps
				### S1 — one
				### S1 — again
				""")).isInstanceOf(PlanFormatException.class).hasMessageContaining("duplicate step id S1");
	}

	@Test
	void rejectsAPlanWithoutTheBlockingOpenQuestionsSection() {
		assertThatThrownBy(() -> PlanParser.parse("""
				# Plan: x
				## Steps
				### S1 — one
				- Acceptance: one
				""")).isInstanceOf(PlanFormatException.class).hasMessageContaining("## Open questions");
	}

	@Test
	void anUnbulletedOpenQuestionStillBlocksApproval() {
		Plan plan = PlanParser.parse("""
				# Plan: x
				## Open questions
				Q1: is archive a status flag?
				## Steps
				### S1 — one
				- Acceptance: one
				""");

		assertThat(plan.openQuestions()).containsExactly("Q1: is archive a status flag?");
	}

	@Test
	void rejectsAPlanWithoutSteps() {
		assertThatThrownBy(() -> PlanParser.parse("# Plan: x\n## Open questions\n- Q1: ?\n"))
			.isInstanceOf(PlanFormatException.class)
			.hasMessageContaining("no '## Steps'");
	}

	@Test
	void stripsAnOuterCodeFence() {
		assertThat(PromptLibrary.stripFences("```markdown\n# Plan: x\n```"))
			.isEqualTo("# Plan: x");
		assertThat(PromptLibrary.stripFences("```json\n{\"title\":\"x\"}\n```")).isEqualTo("{\"title\":\"x\"}");
	}

	@Test
	void stripsAFencedBlockThatFollowsAPreamble() {
		assertThat(PromptLibrary.stripFences("Here is the plan:\n\n```markdown\n# Plan: x\n\n## Steps\n```\n"))
			.isEqualTo("# Plan: x\n\n## Steps");
	}

	@Test
	void parsesJsonWrappedInProse() {
		RunRequest request = PromptLibrary.parseInterpretation(
				"Sure, here you go: {\"title\":\"Add projects\",\"spec\":\"SPEC.md\",\"summary\":\"Do it\"}",
				new ObjectMapper());

		assertThat(request).isEqualTo(new RunRequest("Add projects", "SPEC.md", "Do it"));
	}

	@Test
	void treatsNoneAsNoOpenQuestions() {
		Plan plan = PlanParser.parse("""
				# Plan: x
				## Open questions
				- None
				## Steps
				### S1 — one
				- Acceptance: one
				""");

		assertThat(plan.openQuestions()).isEmpty();
		assertThat(plan.steps()).extracting(Step::id).containsExactly("S1");
		assertThat(plan.steps().getFirst().files()).isEmpty();
	}

}
