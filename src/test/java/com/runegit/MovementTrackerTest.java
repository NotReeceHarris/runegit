package com.runegit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MovementTrackerTest
{
	@Test
	public void firstTickIsOnlyABaseline()
	{
		MovementTracker m = new MovementTracker();
		MovementTracker.Result r = m.onTick(3200, 3200);
		assertEquals(0, r.steps);
		assertFalse(r.teleported);
	}

	@Test
	public void walkingAndRunningCountTiles()
	{
		MovementTracker m = new MovementTracker();
		m.onTick(3200, 3200);
		assertEquals(1, m.onTick(3201, 3200).steps);   // walk
		assertEquals(2, m.onTick(3203, 3200).steps);   // run
		assertEquals(2, m.onTick(3204, 3202).steps);   // run diagonally (chebyshev)
		assertEquals(0, m.onTick(3204, 3202).steps);   // standing still
	}

	@Test
	public void bigJumpIsATeleportNotSteps()
	{
		MovementTracker m = new MovementTracker();
		m.onTick(3200, 3200);
		MovementTracker.Result r = m.onTick(3000, 3500);
		assertEquals(0, r.steps);
		assertTrue(r.teleported);
		// and movement from the new place counts normally again
		assertEquals(1, m.onTick(3001, 3500).steps);
	}

	@Test
	public void resetForgetsPreviousPosition()
	{
		MovementTracker m = new MovementTracker();
		m.onTick(3200, 3200);
		m.reset();
		MovementTracker.Result r = m.onTick(1000, 1000);
		assertEquals(0, r.steps);
		assertFalse(r.teleported);
	}
}
