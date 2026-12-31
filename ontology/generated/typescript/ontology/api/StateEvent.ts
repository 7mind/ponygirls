import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {GateBasis, GateBasis_JsonCodec, GateBasis_UEBACodec} from './GateBasis.js'
import {Phase, Phase_JsonCodec, Phase_UEBACodec} from './Phase.js'
import {Provenance, Provenance_JsonCodec, Provenance_UEBACodec} from './Provenance.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'
import {Resolution, Resolution_JsonCodec, Resolution_UEBACodec} from './Resolution.js'

export class StateEvent implements BaboonGeneratedLatest {
    private readonly _ref: Ref;
    private readonly _scope: string;
    private readonly _subject: Ref;
    private readonly _previous: Ref | undefined;
    private readonly _phase: Phase;
    private readonly _result: Resolution | undefined;
    private readonly _resolution: string | undefined;
    private readonly _evidence: Array<Ref>;
    private readonly _uncertainty: string;
    private readonly _gateBasis: GateBasis;
    private readonly _provenance: Provenance;

    constructor(ref: Ref, scope: string, subject: Ref, previous: Ref | undefined, phase: Phase, result: Resolution | undefined, resolution: string | undefined, evidence: Array<Ref>, uncertainty: string, gateBasis: GateBasis, provenance: Provenance) {
        this._ref = ref
        this._scope = scope
        this._subject = subject
        this._previous = previous
        this._phase = phase
        this._result = result
        this._resolution = resolution
        this._evidence = evidence
        this._uncertainty = uncertainty
        this._gateBasis = gateBasis
        this._provenance = provenance
    }

    public get ref(): Ref {
        return this._ref;
    }
    public get scope(): string {
        return this._scope;
    }
    public get subject(): Ref {
        return this._subject;
    }
    public get previous(): Ref | undefined {
        return this._previous;
    }
    public get phase(): Phase {
        return this._phase;
    }
    public get result(): Resolution | undefined {
        return this._result;
    }
    public get resolution(): string | undefined {
        return this._resolution;
    }
    public get evidence(): Array<Ref> {
        return this._evidence;
    }
    public get uncertainty(): string {
        return this._uncertainty;
    }
    public get gateBasis(): GateBasis {
        return this._gateBasis;
    }
    public get provenance(): Provenance {
        return this._provenance;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ref: this._ref,
            scope: this._scope,
            subject: this._subject,
            previous: this._previous !== undefined ? this._previous : undefined,
            phase: this._phase,
            result: this._result !== undefined ? this._result : undefined,
            resolution: this._resolution !== undefined ? this._resolution : undefined,
            evidence: this._evidence,
            uncertainty: this._uncertainty,
            gateBasis: this._gateBasis,
            provenance: this._provenance
        };
    }

    public with(overrides: {ref?: Ref; scope?: string; subject?: Ref; previous?: Ref | undefined; phase?: Phase; result?: Resolution | undefined; resolution?: string | undefined; evidence?: Array<Ref>; uncertainty?: string; gateBasis?: GateBasis; provenance?: Provenance}): StateEvent {
        return new StateEvent(
            'ref' in overrides ? overrides.ref! : this._ref,
            'scope' in overrides ? overrides.scope! : this._scope,
            'subject' in overrides ? overrides.subject! : this._subject,
            'previous' in overrides ? overrides.previous! : this._previous,
            'phase' in overrides ? overrides.phase! : this._phase,
            'result' in overrides ? overrides.result! : this._result,
            'resolution' in overrides ? overrides.resolution! : this._resolution,
            'evidence' in overrides ? overrides.evidence! : this._evidence,
            'uncertainty' in overrides ? overrides.uncertainty! : this._uncertainty,
            'gateBasis' in overrides ? overrides.gateBasis! : this._gateBasis,
            'provenance' in overrides ? overrides.provenance! : this._provenance
        );
    }

    public static fromPlain(obj: {ref: Ref; scope: string; subject: Ref; previous: Ref | undefined; phase: Phase; result: Resolution | undefined; resolution: string | undefined; evidence: Array<Ref>; uncertainty: string; gateBasis: GateBasis; provenance: Provenance}): StateEvent {
        return new StateEvent(
            obj.ref,
            obj.scope,
            obj.subject,
            obj.previous,
            obj.phase,
            obj.result,
            obj.resolution,
            obj.evidence,
            obj.uncertainty,
            obj.gateBasis,
            obj.provenance
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return StateEvent.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return StateEvent.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#StateEvent'
    public baboonTypeIdentifier() {
        return StateEvent.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return StateEvent.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return StateEvent.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return StateEvent.BaboonMinReaderVersions
    }
    public static jsonCodec(): StateEvent_JsonCodec {
        return StateEvent_JsonCodec.instance
    }
    public static binCodec(): StateEvent_UEBACodec {
        return StateEvent_UEBACodec.instance
    }
}

export class StateEvent_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: StateEvent): unknown {
        if (this !== StateEvent_JsonCodec.lazyInstance.value) {
          return StateEvent_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ref": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.ref),
            "scope": value.scope,
            "subject": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.subject),
            "previous": value.previous === undefined ? null : Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.previous),
            "phase": Phase_JsonCodec.instance.encode(BaboonCodecContext.Default, value.phase),
            "result": value.result === undefined ? null : Resolution_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
            "resolution": value.resolution === undefined ? null : value.resolution,
            "evidence": Array.from(value.evidence).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "uncertainty": value.uncertainty,
            "gateBasis": GateBasis_JsonCodec.instance.encode(BaboonCodecContext.Default, value.gateBasis),
            "provenance": Provenance_JsonCodec.instance.encode(BaboonCodecContext.Default, value.provenance),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): StateEvent {
        if (this !== StateEvent_JsonCodec .lazyInstance.value) {
            return StateEvent_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new StateEvent (
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["ref"]),
            obj["scope"] as string,
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["subject"]),
            obj["previous"] === undefined || obj["previous"] === null ? undefined : obj["previous"] === undefined || obj["previous"] === null ? undefined : Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["previous"]),
            Phase_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["phase"]),
            obj["result"] === undefined || obj["result"] === null ? undefined : obj["result"] === undefined || obj["result"] === null ? undefined : Resolution_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
            obj["resolution"] === undefined || obj["resolution"] === null ? undefined : obj["resolution"] === undefined || obj["resolution"] === null ? undefined : obj["resolution"] as string,
            (obj["evidence"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["uncertainty"] as string,
            GateBasis_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["gateBasis"]),
            Provenance_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["provenance"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return StateEvent_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return StateEvent_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#StateEvent'
    public baboonTypeIdentifier() {
        return StateEvent_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new StateEvent_JsonCodec())
    public static get instance(): StateEvent_JsonCodec {
        return StateEvent_JsonCodec.lazyInstance.value
    }
}

export class StateEvent_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: StateEvent, writer: BaboonBinWriter): void {
        if (this !== StateEvent_UEBACodec.lazyInstance.value) {
            StateEvent_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.ref, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.subject, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.previous === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Ref_UEBACodec.instance.encode(ctx, value.previous, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([22, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Phase_UEBACodec.instance.encode(ctx, value.phase, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.result === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Resolution_UEBACodec.instance.encode(ctx, value.result, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.resolution === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.resolution);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.uncertainty);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                GateBasis_UEBACodec.instance.encode(ctx, value.gateBasis, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Provenance_UEBACodec.instance.encode(ctx, value.provenance, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Ref_UEBACodec.instance.encode(ctx, value.ref, writer);
            BinTools.writeString(writer, value.scope);
            Ref_UEBACodec.instance.encode(ctx, value.subject, writer);
            if (value.previous === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Ref_UEBACodec.instance.encode(ctx, value.previous, writer);
            }
            Phase_UEBACodec.instance.encode(ctx, value.phase, writer);
            if (value.result === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Resolution_UEBACodec.instance.encode(ctx, value.result, writer);
            }
            if (value.resolution === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.resolution);
            }
            BinTools.writeI32(writer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeString(writer, value.uncertainty);
            GateBasis_UEBACodec.instance.encode(ctx, value.gateBasis, writer);
            Provenance_UEBACodec.instance.encode(ctx, value.provenance, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): StateEvent {
        if (this !== StateEvent_UEBACodec .lazyInstance.value) {
            return StateEvent_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 8);
        if (ctx.useIndices && indexCount !== 8) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ref = Ref_UEBACodec.instance.decode(ctx, reader);
        const scope = BinTools.readString(reader);
        const subject = Ref_UEBACodec.instance.decode(ctx, reader);
        const previous = (!BinTools.readBool(reader) ? undefined : Ref_UEBACodec.instance.decode(ctx, reader));
        const phase = Phase_UEBACodec.instance.decode(ctx, reader);
        const result = (!BinTools.readBool(reader) ? undefined : Resolution_UEBACodec.instance.decode(ctx, reader));
        const resolution = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const evidence = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const uncertainty = BinTools.readString(reader);
        const gateBasis = GateBasis_UEBACodec.instance.decode(ctx, reader);
        const provenance = Provenance_UEBACodec.instance.decode(ctx, reader);
        return new StateEvent(
            ref,
            scope,
            subject,
            previous,
            phase,
            result,
            resolution,
            evidence,
            uncertainty,
            gateBasis,
            provenance,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return StateEvent_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return StateEvent_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#StateEvent'
    public baboonTypeIdentifier() {
        return StateEvent_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new StateEvent_UEBACodec())
    public static get instance(): StateEvent_UEBACodec {
        return StateEvent_UEBACodec.lazyInstance.value
    }
}