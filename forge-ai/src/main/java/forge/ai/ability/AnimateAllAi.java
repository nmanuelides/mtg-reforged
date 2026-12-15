package forge.ai.ability;

import forge.ai.AiAbilityDecision;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtilCard;
import forge.ai.SpellAbilityAi;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

public class AnimateAllAi extends SpellAbilityAi {

    @Override
    protected AiAbilityDecision canPlay(Player aiPlayer, SpellAbility sa) {
        String logic = sa.getParamOrDefault("AILogic", "");

        if ("CreatureAdvantage".equals(logic) && !aiPlayer.getCreaturesInPlay().isEmpty()) {
            // TODO: improve this or implement a better logic for abilities like Oko, the Trickster ultimate
            for (Card c : aiPlayer.getCreaturesInPlay()) {
                if (ComputerUtilCard.doesCreatureAttackAI(aiPlayer, c)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
        }

        if ("PumpAttackersX".equals(logic)) {
            // Mirror Entity: after blocks, make every attacker X/X when X beats the biggest one
            final forge.game.phase.PhaseHandler ph = aiPlayer.getGame().getPhaseHandler();
            final forge.game.combat.Combat combat = aiPlayer.getGame().getCombat();
            if (!ph.isPlayerTurn(aiPlayer) || !ph.is(forge.game.phase.PhaseType.COMBAT_DECLARE_BLOCKERS) || combat == null) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            int maxPower = -1;
            for (Card c : combat.getAttackers()) {
                if (c.getController().equals(aiPlayer)) {
                    maxPower = Math.max(maxPower, c.getNetPower());
                }
            }
            if (maxPower < 0) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            final int x = forge.ai.ComputerUtilCost.setMaxXValue(sa, aiPlayer, false);
            return x > maxPower ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                    : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if ("Always".equals(logic)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player aiPlayer, SpellAbility sa, boolean mandatory) {
        if (mandatory) {
            return super.doTriggerNoCost(aiPlayer, sa, mandatory);
        }
        return canPlay(aiPlayer, sa);
    }

}
