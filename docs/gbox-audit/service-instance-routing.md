# Service instance routing gap

Status: incomplete; implementation must change the whole chain together.

## Observed current path

- GuestContext owns instanceId, but GuestJobScheduler receives only guestPackage.
- CrossProcClient.ServiceRequest and CrossProcProtocol.Request carry caller package, target package, class and Intent URI; there is no explicit target user/instance.
- CrossProcessBroker chooses processIndexFor(targetPackage), which resolves registry.find(packageName). Explicit process names use a package-only process key.
- ProcessAgent forwards bindAndGet/startAndForget without instance identity; unbindComponent accepts package/class only.
- GuestServiceHost.resolve can select callerInstanceId, but returns ComponentName, losing that selection. ensureRunning resolves registry.find(component.packageName) again. running, foregroundIds, lifecycleAffinity and connectionOf refer to package/class keys.

## Required coordinated change

1. Define a resolved service identity containing package, user, instance and component. Keep component alone only for framework callback display.
2. Carry explicit identity in a versioned Binder request for bind/start/unbind/watch/unwatch. Avoid using business Intent extras as trusted ownership metadata.
3. Resolve target identity once, check registry membership, assign process slots by instance and process name, and pass it unchanged to Agent and service creation.
4. Key running services, foreground state, lifecycle affinity, connections and death watches consistently. Define stopService/stopSelf/unbind behavior using the originating identity.
5. Route JobInfo metadata and mapping by the same identity and restore guest-visible parameters without leaking routing fields.
6. Migrate legacy package-only jobs/sessions explicitly to the default instance; reject ambiguous legacy state rather than redirecting it.

## Verification needed

- Two instances of the same fixture service return distinct Binder/data identities.
- Bind/unbind/start/stop and process death in one instance leave the other intact.
- Same guest job ID in two instances schedules, queries, executes and completes independently.
- Existing microG/Play cross-package service bindings continue to work.
- User identity requires registry support beyond the current package+instance key.

Source evidence: CrossProcProtocol.kt Request/readRequest; CrossProcClient.kt ServiceRequest/bind; ContainerBrokerService.kt processIndexFor and forwarding; ProcessAgent.kt transaction dispatch; GuestServiceHost.kt resolve, ensureRunning and running maps. These are current-project findings, not claims that GBox uses the same protocol.
