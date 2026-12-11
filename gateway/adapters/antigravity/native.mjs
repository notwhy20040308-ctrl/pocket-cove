import { createNativeConnection } from "./native-connection.mjs";
import { createNativeExecution } from "./native-execution.mjs";
import { createNativeModelsAndCommands } from "./native-models-and-commands.mjs";
import { createNativeDelivery } from "./native-delivery.mjs";
import { createNativeTurnActions } from "./native-turn-actions.mjs";
import { questionPort } from "./pending-interactions.mjs";
import { createScheduledTasks } from "./scheduled-tasks.mjs";

export { antigravityUserBody, pocketAntigravityInput } from "./native-turn-actions.mjs";

export function antigravityAgentApi(config, modelProfiles, readActivity = () => undefined, rememberReplies = () => {}, readWorkspace = () => undefined, readToolConfig = () => undefined) {
  const connection = createNativeConnection(config, readWorkspace);
  const execution = createNativeExecution(connection, readActivity, rememberReplies);
  // Steering and model controls only need the live execution, including when its input is far behind the tail.
  const control = { ...execution, currentExecution: (channel, id, summaries) =>
    execution.currentExecution(channel, id, summaries, false) };
  const models = createNativeModelsAndCommands(config, connection, control, modelProfiles, readWorkspace, readToolConfig);
  const delivery = createNativeDelivery(config, connection, control, models, modelProfiles);
  const actions = createNativeTurnActions(config, connection, execution);
  const { sessions, has, hasRegistered, endpoints, nativeRequest, owner, readSummaries,
    pinnedIds, setPinned, validate, queuedInputs, registeredIds, registerSession } = connection;
  const { activeTurn, recentState, probeState, cachedProbeState, watch, pollExecution, executionTail } = execution;
  const { discoverSlashCommands, modelLabels, readModelSettings, writeModelSettings,
    prepareProfileDelivery, sessionInfo, deliveryProfile } = models;
  const { send, prepareIdle, startIdle, prepareSteer, steer, interrupt, prepareImages, create } = delivery;
  const { turnActionFacts, rollbackTurn, revertedSince, observe } = actions;
  const pendingInteractions = questionPort({ config, sessions, has, owner, connections: endpoints, executionTail, nativeRequest,
    views: () => endpoints().then(connections => readSummaries(connections, false)) });

  return {
    scheduledTasks: createScheduledTasks(connection),
    quotaClient: { endpoints, nativeRequest },
    pinnedIds, setPinned, pendingInteractions, has, hasRegistered, validate, send, discoverSlashCommands, queuedInputs, activeTurn,
    recentState, probeState, cachedProbeState, modelLabels, watch, pollExecution, readModelSettings, writeModelSettings,
    prepareProfileDelivery, turnActionFacts, rollbackTurn, revertedSince, registeredIds, sessionInfo, deliveryProfile,
    prepareIdle, startIdle, prepareSteer, steer, interrupt, prepareImages, observe, create, registerSession,
  };
}
