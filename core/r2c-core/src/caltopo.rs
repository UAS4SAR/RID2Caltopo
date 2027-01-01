//! CalTopo client decisions. Android and Apple already share these rules.

pub const PERSONAL_PROFILE_ID: &str = "personal";

pub fn team_usable(team_credentials_present: bool, team_access_refused: bool) -> bool {
    team_credentials_present && !team_access_refused
}

pub fn initial_uses_personal(stored: bool, team_credentials_present: bool) -> bool {
    stored || !team_credentials_present
}

pub fn resolve_restored_profile_id(
    last_selected: &str,
    personal_available: bool,
    default_team: &str,
    known_teams: &[String],
) -> String {
    let last = last_selected.trim();
    if last == PERSONAL_PROFILE_ID {
        return if personal_available {
            PERSONAL_PROFILE_ID.to_string()
        } else {
            default_team.to_string()
        };
    }
    if !last.is_empty() && (known_teams.is_empty() || known_teams.iter().any(|id| id == last)) {
        return last.to_string();
    }
    default_team.to_string()
}

pub fn resolve_open_profile_id(
    last_selected: &str,
    personal_available: bool,
    default_team: &str,
    known_teams: &[String],
    team_usable: bool,
) -> String {
    if !team_usable {
        return PERSONAL_PROFILE_ID.to_string();
    }
    let restored = resolve_restored_profile_id(last_selected, personal_available, default_team, known_teams);
    if restored.is_empty() {
        PERSONAL_PROFILE_ID.to_string()
    } else {
        restored
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn open_profile_matches_shared_fixture_cases() {
        assert_eq!(
            resolve_open_profile_id("", false, "", &[], team_usable(false, false)),
            "personal"
        );
        assert_eq!(
            resolve_open_profile_id("personal", false, "home", &["home".into()], team_usable(true, false)),
            "home"
        );
        assert_eq!(
            resolve_open_profile_id("home", false, "home", &["home".into()], team_usable(true, true)),
            "personal"
        );
        assert!(initial_uses_personal(false, false));
        assert!(!team_usable(true, true));
    }
}
