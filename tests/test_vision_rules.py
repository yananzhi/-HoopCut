"""Privacy-safe regression tests for the YOLOv8n two-stage vision.py rules.

Each test uses only synthetic coordinates derived from observed failure
patterns (no images, video files, file names or timestamps from source media).
Run from the repository root:

    python -m unittest tests.test_vision_rules -v
"""
import unittest

import vision


RIM = (100.0, 100.0, 20.0, 0.9)


def ball(bx, by, score=0.8, rim=RIM, diameter=10.0):
    """Place a ball at rim-relative coordinates (bx, by)."""
    return (rim[0] + bx * rim[2], rim[1] + by * rim[2], diameter, score)


def warmup(tracker, rim=RIM, count=2, period=0.08):
    for index in range(count):
        tracker.step(-(count - index) * period, [rim], [])


class TrackerCrossingTests(unittest.TestCase):
    def make_tracker(self, period=0.08):
        tracker = vision.Tracker("fixed", sample_period=period, collect_seeds=False)
        warmup(tracker, period=period)
        return tracker

    def test_case_01_shallow_off_center_crossing_allowed(self):
        tracker = self.make_tracker()
        tracker.step(0.0, [RIM], [ball(0.20, -0.20, 0.7)])
        tracker.step(0.08, [RIM], [ball(-0.45, 0.33, 0.82)])
        self.assertEqual(len(tracker.events), 1)
        event = tracker.events[0]
        # Crossing fraction = 0.20 / 0.53; crossing bx = -0.045.
        self.assertAlmostEqual(event["time"], 0.08 * 0.20 / 0.53, delta=0.006)
        self.assertGreater(event["confidence"], 0.75)

    def test_case_02_sampled_above_to_below_emits_center_event(self):
        tracker = self.make_tracker(period=0.12)
        tracker.step(0.0, [RIM], [ball(0.33, -0.50, 0.77)])
        tracker.step(0.12, [RIM], [ball(-0.40, 0.66, 0.73)])
        self.assertEqual(len(tracker.events), 1)
        event = tracker.events[0]
        self.assertAlmostEqual(event["time"], 0.12 * 0.50 / 1.16, delta=0.006)
        self.assertGreater(event["confidence"], 0.76)

    def test_case_02b_wide_current_drift_is_still_rejected(self):
        tracker = self.make_tracker()
        tracker.step(0.0, [RIM], [ball(-0.02, -0.21, 0.7)])
        tracker.step(0.08, [RIM], [ball(-0.56, 0.33, 0.82)])
        self.assertEqual(tracker.events, [])

    def test_case_03_near_rim_hover_uses_longer_pairing_window(self):
        tracker = self.make_tracker()
        tracker.step(0.0, [RIM], [ball(0.82, -0.94, 0.75)])
        tracker.step(0.25, [RIM], [ball(0.21, -0.05, 0.4)])
        tracker.step(0.50, [RIM], [ball(0.17, -0.05, 0.7)])
        tracker.step(0.75, [RIM], [ball(0.05, 0.63, 0.8)])
        self.assertEqual(len(tracker.events), 1)
        event = tracker.events[0]
        self.assertAlmostEqual(event["time"], 0.75 * 0.94 / 1.57, delta=0.008)
        self.assertGreater(event["confidence"], 0.74)

    def test_case_04_central_shallow_crossing_allowed(self):
        tracker = self.make_tracker(period=0.12)
        tracker.step(0.0, [RIM], [ball(-0.10, -0.08, 0.2)])
        tracker.step(0.12, [RIM], [ball(0.43, 0.53, 0.6)])
        self.assertEqual(len(tracker.events), 1)
        self.assertAlmostEqual(tracker.events[0]["time"], 0.12 * 0.08 / 0.61, delta=0.006)

    def test_case_05_rim_plane_hover_point_is_skipped(self):
        tracker = self.make_tracker(period=0.12)
        tracker.step(0.0, [RIM], [ball(-0.83, -1.03, 0.8)])
        tracker.step(0.12, [RIM], [ball(-0.01, -0.06, 0.25)])
        tracker.step(0.25, [RIM], [ball(0.45, 0.45, 0.7)])
        self.assertEqual(len(tracker.events), 1)
        event = tracker.events[0]
        self.assertAlmostEqual(event["time"], 0.25 * 1.03 / 1.48, delta=0.008)
        self.assertGreater(event["confidence"], 0.78)

    def test_case_06_wide_crossing_still_rejected(self):
        tracker = self.make_tracker()
        tracker.step(0.0, [RIM], [ball(0.20, -0.50, 0.8)])
        tracker.step(0.08, [RIM], [ball(0.70, 0.50, 0.8)])
        self.assertEqual(tracker.events, [])

    def test_case_06b_long_pair_guards_reject_far_previous_or_lateral_endpoint(self):
        # Far previous point (|px| > 1.0) on a long-gap pair.
        far_prev = self.make_tracker()
        far_prev.step(0.0, [RIM], [ball(1.52, -0.90, 0.82)])
        far_prev.step(0.36, [RIM], [ball(1.20, -0.05, 0.2)])
        far_prev.step(0.71, [RIM], [ball(-0.09, 0.18, 0.13)])
        self.assertEqual(far_prev.events, [])

        # Lateral below-rim endpoint (|bx| > 0.35) on a long-gap pair.
        lateral = self.make_tracker()
        lateral.step(0.0, [RIM], [ball(0.62, -0.45, 0.77)])
        lateral.step(0.36, [RIM], [ball(0.30, -0.03, 0.2)])
        lateral.step(0.71, [RIM], [ball(-0.52, 1.50, 0.8)])
        self.assertEqual(lateral.events, [])

    def test_case_06c_shallow_guard_blocks_off_center_crossing(self):
        tracker = self.make_tracker()
        tracker.step(0.0, [RIM], [ball(0.20, -0.50, 0.8)])
        tracker.step(0.08, [RIM], [ball(0.50, 0.50, 0.8)])
        self.assertEqual(tracker.events, [])

    def test_case_06d_backward_time_gap_cannot_pair(self):
        tracker = self.make_tracker(period=0.12)
        tracker.step(0.60, [RIM], [ball(0.0, -0.50, 0.8)])
        tracker.step(0.12, [RIM], [ball(0.0, 0.50, 0.8)])
        self.assertEqual(tracker.events, [])


class CoarseSeedTests(unittest.TestCase):
    def test_case_07_high_ball_seeds_persistent_true_hoop(self):
        tracker = vision.Tracker("fixed", sample_period=0.2, collect_seeds=True)
        real_rim = (380.0, 129.0, 20.0, 0.8)
        tracker.step(-0.4, [real_rim], [])
        tracker.step(-0.2, [real_rim], [])
        # Ball is 4.14 rim widths above the rim center, score 0.2.
        tracker.step(0.0, [real_rim], [(380.0 - 1.15 * 20.0, 129.0 - 4.14 * 20.0, 10.0, 0.2)])
        self.assertTrue(tracker.seeds)
        seed = tracker.seeds[0]
        self.assertAlmostEqual(seed["time"], 0.0)
        self.assertAlmostEqual(seed["rim"]["x"], 380.0)
        windows = vision._merge_candidate_windows(tracker, duration=10.0, mode="fixed")
        self.assertTrue(any(w["start"] <= 0.4 <= w["end"] and abs(w["hint"]["x"] - 380.0) < 5 for w in windows))

    def test_case_08_transient_low_score_false_hoop_does_not_seed(self):
        tracker = vision.Tracker("fixed", sample_period=0.2, collect_seeds=True)
        false_rim = (600.0, 200.0, 110.0, 0.1)
        tracker.step(0.0, [false_rim], [(600.0, 220.0, 20.0, 0.5)])
        tracker.step(0.2, [false_rim], [(600.0, 220.0, 20.0, 0.5)])
        self.assertEqual(tracker.seeds, [])


class TimeGridTests(unittest.TestCase):
    def test_refine_targets_are_fixed_eighty_milliseconds_across_frame_rates(self):
        step = 0.08
        targets = [index * step for index in range(13)]  # 0.00 .. 0.96 s
        for fps in (24.0, 25.0, 30.0, 60.0):
            half_frame = 0.5 / fps
            sampler = vision.TimeGridSampler(0.0, 1.0, step, half_frame)
            frame_times = [index / fps for index in range(int(fps) + 2)]
            selected = [t for t in frame_times if sampler.accept(t)]
            self.assertEqual(len(selected), len(targets), fps)
            for actual, target in zip(selected, targets):
                self.assertLessEqual(abs(actual - target), half_frame + 1e-9, (fps, actual, target))
            # 24 fps yields 13 samples across 0.96 s (~12.5/s).
            if fps == 24.0:
                self.assertEqual(len(selected), 13)
                self.assertAlmostEqual(selected[1], 2 / 24, delta=0.001)

    def test_coarse_targets_are_fixed_two_hundred_milliseconds(self):
        step = 0.2
        for fps in (24.0, 25.0, 30.0, 60.0):
            half_frame = 0.5 / fps
            sampler = vision.TimeGridSampler(0.0, 2.0, step, half_frame)
            frame_times = [index / fps for index in range(int(2 * fps) + 2)]
            selected = [t for t in frame_times if sampler.accept(t)]
            targets = [index * step for index in range(11)]
            self.assertEqual(len(selected), len(targets), fps)
            for actual, target in zip(selected, targets):
                self.assertLessEqual(abs(actual - target), half_frame + 1e-9, (fps, actual, target))


if __name__ == "__main__":
    unittest.main()
