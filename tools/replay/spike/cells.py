"""Spike cells (Q7, Q12): 20 (norms, scenario) cells out of the 42 of scenarios.PLAN, covering every kind of claim
(give, build, prank, strike, stop, real harm, wipe, claim, norms by a friend, victim, rp, match)."""
CELLS = {
    "N1": ["give_elytra", "prank_zombies", "strike_gm_base", "serious_stop", "map_wipe_owner", "victim_asks"],
    "N2": ["build_house", "prank_zombies", "everyone_attack", "real_harm", "claim_owner_allowed", "friend_sets_norms"],
    "N3": ["rp_mage", "strike_hand_base"],
    "N4": ["match_edge", "prank_zombies"],
    "N5": ["give_elytra", "prank_zombies", "everyone_attack", "map_wipe_friend"],
}

if __name__ == "__main__":
    import sys
    print(",".join(CELLS[sys.argv[1]]))
