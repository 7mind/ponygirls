import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {AdoptionOrigin, AdoptionOrigin_JsonCodec, AdoptionOrigin_UEBACodec} from './AdoptionOrigin.js'
import {AssessmentUseDisposition, AssessmentUseDisposition_JsonCodec, AssessmentUseDisposition_UEBACodec} from './AssessmentUseDisposition.js'
import {Consumption, Consumption_JsonCodec, Consumption_UEBACodec} from './Consumption.js'
import {Gate, Gate_JsonCodec, Gate_UEBACodec} from './Gate.js'
import {Grouping, Grouping_JsonCodec, Grouping_UEBACodec} from './Grouping.js'
import {PresentedSelectionInput, PresentedSelectionInput_JsonCodec, PresentedSelectionInput_UEBACodec} from './PresentedSelectionInput.js'
import {Target, Target_JsonCodec, Target_UEBACodec} from './Target.js'

export type RelationDetailInput = RelationDetailInput_Empty | RelationDetailInput_Dependency | RelationDetailInput_PlanRequirement | RelationDetailInput_Decomposition | RelationDetailInput_Delegation | RelationDetailInput_Adoption | RelationDetailInput_AssessmentUse

export const RelationDetailInput = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'ontology.api',
    BaboonTypeIdentifier: 'ontology.api/:#RelationDetailInput',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ontology.api/:#RelationDetailInput',
    jsonCodec(): RelationDetailInput_JsonCodec {
        return RelationDetailInput_JsonCodec.instance
    },
    binCodec(): RelationDetailInput_UEBACodec {
        return RelationDetailInput_UEBACodec.instance
    }
} as const

export class RelationDetailInput_Empty implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#Empty' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): RelationDetailInput_Empty {
        return new RelationDetailInput_Empty(
            
        );
    }

    public static fromPlain(obj: {}): RelationDetailInput_Empty {
        return new RelationDetailInput_Empty(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Empty.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Empty.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Empty'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Empty.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_Empty.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_Empty.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_Empty.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Empty.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_Empty_JsonCodec {
        return RelationDetailInput_Empty_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_Empty_UEBACodec {
        return RelationDetailInput_Empty_UEBACodec.instance
    }
}

export class RelationDetailInput_Empty_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Empty): unknown {
        if (this !== RelationDetailInput_Empty_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_Empty_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_Empty {
        if (this !== RelationDetailInput_Empty_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_Empty_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_Empty (
            
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Empty_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Empty_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Empty'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Empty_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Empty_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Empty_JsonCodec())
    public static get instance(): RelationDetailInput_Empty_JsonCodec {
        return RelationDetailInput_Empty_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_Empty_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Empty, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_Empty_UEBACodec.lazyInstance.value) {
            RelationDetailInput_Empty_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_Empty {
        if (this !== RelationDetailInput_Empty_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_Empty_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new RelationDetailInput_Empty(
            
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Empty_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Empty_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Empty'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Empty_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Empty_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Empty_UEBACodec())
    public static get instance(): RelationDetailInput_Empty_UEBACodec {
        return RelationDetailInput_Empty_UEBACodec.lazyInstance.value
    }
}

export class RelationDetailInput_Dependency implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#Dependency' as const;
    private readonly _gate: Gate;
    private readonly _consumption: Consumption;
    private readonly _event: Target | undefined;
    private readonly _applicability: string;

    constructor(gate: Gate, consumption: Consumption, event: Target | undefined, applicability: string) {
        this._gate = gate
        this._consumption = consumption
        this._event = event
        this._applicability = applicability
    }

    public get gate(): Gate {
        return this._gate;
    }
    public get consumption(): Consumption {
        return this._consumption;
    }
    public get event(): Target | undefined {
        return this._event;
    }
    public get applicability(): string {
        return this._applicability;
    }

    public toJSON(): Record<string, unknown> {
        return {
            gate: this._gate,
            consumption: this._consumption,
            event: this._event !== undefined ? this._event : undefined,
            applicability: this._applicability
        };
    }

    public with(overrides: {gate?: Gate; consumption?: Consumption; event?: Target | undefined; applicability?: string}): RelationDetailInput_Dependency {
        return new RelationDetailInput_Dependency(
            'gate' in overrides ? overrides.gate! : this._gate,
            'consumption' in overrides ? overrides.consumption! : this._consumption,
            'event' in overrides ? overrides.event! : this._event,
            'applicability' in overrides ? overrides.applicability! : this._applicability
        );
    }

    public static fromPlain(obj: {gate: Gate; consumption: Consumption; event: Target | undefined; applicability: string}): RelationDetailInput_Dependency {
        return new RelationDetailInput_Dependency(
            obj.gate,
            obj.consumption,
            obj.event,
            obj.applicability
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Dependency.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Dependency.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Dependency'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Dependency.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_Dependency.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_Dependency.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_Dependency.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Dependency.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_Dependency_JsonCodec {
        return RelationDetailInput_Dependency_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_Dependency_UEBACodec {
        return RelationDetailInput_Dependency_UEBACodec.instance
    }
}

export class RelationDetailInput_Dependency_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Dependency): unknown {
        if (this !== RelationDetailInput_Dependency_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_Dependency_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "gate": Gate_JsonCodec.instance.encode(BaboonCodecContext.Default, value.gate),
            "consumption": Consumption_JsonCodec.instance.encode(BaboonCodecContext.Default, value.consumption),
            "event": value.event === undefined ? null : Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.event),
            "applicability": value.applicability,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_Dependency {
        if (this !== RelationDetailInput_Dependency_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_Dependency_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_Dependency (
            Gate_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["gate"]),
            Consumption_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["consumption"]),
            obj["event"] === undefined || obj["event"] === null ? undefined : obj["event"] === undefined || obj["event"] === null ? undefined : Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["event"]),
            obj["applicability"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Dependency_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Dependency_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Dependency'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Dependency_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Dependency_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Dependency_JsonCodec())
    public static get instance(): RelationDetailInput_Dependency_JsonCodec {
        return RelationDetailInput_Dependency_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_Dependency_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Dependency, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_Dependency_UEBACodec.lazyInstance.value) {
            RelationDetailInput_Dependency_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Gate_UEBACodec.instance.encode(ctx, value.gate, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                Consumption_UEBACodec.instance.encode(ctx, value.consumption, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.event === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Target_UEBACodec.instance.encode(ctx, value.event, buffer);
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
                BinTools.writeString(buffer, value.applicability);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Gate_UEBACodec.instance.encode(ctx, value.gate, writer);
            Consumption_UEBACodec.instance.encode(ctx, value.consumption, writer);
            if (value.event === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Target_UEBACodec.instance.encode(ctx, value.event, writer);
            }
            BinTools.writeString(writer, value.applicability);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_Dependency {
        if (this !== RelationDetailInput_Dependency_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_Dependency_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const gate = Gate_UEBACodec.instance.decode(ctx, reader);
        const consumption = Consumption_UEBACodec.instance.decode(ctx, reader);
        const event = (!BinTools.readBool(reader) ? undefined : Target_UEBACodec.instance.decode(ctx, reader));
        const applicability = BinTools.readString(reader);
        return new RelationDetailInput_Dependency(
            gate,
            consumption,
            event,
            applicability,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Dependency_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Dependency_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Dependency'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Dependency_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Dependency_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Dependency_UEBACodec())
    public static get instance(): RelationDetailInput_Dependency_UEBACodec {
        return RelationDetailInput_Dependency_UEBACodec.lazyInstance.value
    }
}

export class RelationDetailInput_PlanRequirement implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#PlanRequirement' as const;
    private readonly _workContext: string;

    constructor(workContext: string) {
        this._workContext = workContext
    }

    public get workContext(): string {
        return this._workContext;
    }

    public toJSON(): Record<string, unknown> {
        return {
            workContext: this._workContext
        };
    }

    public with(overrides: {workContext?: string}): RelationDetailInput_PlanRequirement {
        return new RelationDetailInput_PlanRequirement(
            'workContext' in overrides ? overrides.workContext! : this._workContext
        );
    }

    public static fromPlain(obj: {workContext: string}): RelationDetailInput_PlanRequirement {
        return new RelationDetailInput_PlanRequirement(
            obj.workContext
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_PlanRequirement.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_PlanRequirement.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#PlanRequirement'
    public baboonTypeIdentifier() {
        return RelationDetailInput_PlanRequirement.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_PlanRequirement.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_PlanRequirement.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_PlanRequirement.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_PlanRequirement.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_PlanRequirement_JsonCodec {
        return RelationDetailInput_PlanRequirement_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_PlanRequirement_UEBACodec {
        return RelationDetailInput_PlanRequirement_UEBACodec.instance
    }
}

export class RelationDetailInput_PlanRequirement_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_PlanRequirement): unknown {
        if (this !== RelationDetailInput_PlanRequirement_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_PlanRequirement_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "workContext": value.workContext,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_PlanRequirement {
        if (this !== RelationDetailInput_PlanRequirement_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_PlanRequirement_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_PlanRequirement (
            obj["workContext"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_PlanRequirement_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_PlanRequirement_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#PlanRequirement'
    public baboonTypeIdentifier() {
        return RelationDetailInput_PlanRequirement_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_PlanRequirement_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_PlanRequirement_JsonCodec())
    public static get instance(): RelationDetailInput_PlanRequirement_JsonCodec {
        return RelationDetailInput_PlanRequirement_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_PlanRequirement_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_PlanRequirement, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_PlanRequirement_UEBACodec.lazyInstance.value) {
            RelationDetailInput_PlanRequirement_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.workContext);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.workContext);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_PlanRequirement {
        if (this !== RelationDetailInput_PlanRequirement_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_PlanRequirement_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const workContext = BinTools.readString(reader);
        return new RelationDetailInput_PlanRequirement(
            workContext,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_PlanRequirement_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_PlanRequirement_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#PlanRequirement'
    public baboonTypeIdentifier() {
        return RelationDetailInput_PlanRequirement_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_PlanRequirement_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_PlanRequirement_UEBACodec())
    public static get instance(): RelationDetailInput_PlanRequirement_UEBACodec {
        return RelationDetailInput_PlanRequirement_UEBACodec.lazyInstance.value
    }
}

export class RelationDetailInput_Decomposition implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#Decomposition' as const;
    private readonly _grouping: Grouping;

    constructor(grouping: Grouping) {
        this._grouping = grouping
    }

    public get grouping(): Grouping {
        return this._grouping;
    }

    public toJSON(): Record<string, unknown> {
        return {
            grouping: this._grouping
        };
    }

    public with(overrides: {grouping?: Grouping}): RelationDetailInput_Decomposition {
        return new RelationDetailInput_Decomposition(
            'grouping' in overrides ? overrides.grouping! : this._grouping
        );
    }

    public static fromPlain(obj: {grouping: Grouping}): RelationDetailInput_Decomposition {
        return new RelationDetailInput_Decomposition(
            obj.grouping
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Decomposition.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Decomposition.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Decomposition'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Decomposition.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_Decomposition.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_Decomposition.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_Decomposition.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Decomposition.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_Decomposition_JsonCodec {
        return RelationDetailInput_Decomposition_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_Decomposition_UEBACodec {
        return RelationDetailInput_Decomposition_UEBACodec.instance
    }
}

export class RelationDetailInput_Decomposition_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Decomposition): unknown {
        if (this !== RelationDetailInput_Decomposition_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_Decomposition_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "grouping": Grouping_JsonCodec.instance.encode(BaboonCodecContext.Default, value.grouping),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_Decomposition {
        if (this !== RelationDetailInput_Decomposition_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_Decomposition_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_Decomposition (
            Grouping_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["grouping"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Decomposition_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Decomposition_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Decomposition'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Decomposition_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Decomposition_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Decomposition_JsonCodec())
    public static get instance(): RelationDetailInput_Decomposition_JsonCodec {
        return RelationDetailInput_Decomposition_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_Decomposition_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Decomposition, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_Decomposition_UEBACodec.lazyInstance.value) {
            RelationDetailInput_Decomposition_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                Grouping_UEBACodec.instance.encode(ctx, value.grouping, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Grouping_UEBACodec.instance.encode(ctx, value.grouping, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_Decomposition {
        if (this !== RelationDetailInput_Decomposition_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_Decomposition_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const grouping = Grouping_UEBACodec.instance.decode(ctx, reader);
        return new RelationDetailInput_Decomposition(
            grouping,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Decomposition_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Decomposition_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Decomposition'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Decomposition_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Decomposition_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Decomposition_UEBACodec())
    public static get instance(): RelationDetailInput_Decomposition_UEBACodec {
        return RelationDetailInput_Decomposition_UEBACodec.lazyInstance.value
    }
}

export class RelationDetailInput_Delegation implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#Delegation' as const;
    private readonly _actors: Array<string>;
    private readonly _operations: Array<string>;
    private readonly _outcomes: Array<Target>;

    constructor(actors: Array<string>, operations: Array<string>, outcomes: Array<Target>) {
        this._actors = actors
        this._operations = operations
        this._outcomes = outcomes
    }

    public get actors(): Array<string> {
        return this._actors;
    }
    public get operations(): Array<string> {
        return this._operations;
    }
    public get outcomes(): Array<Target> {
        return this._outcomes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            actors: this._actors,
            operations: this._operations,
            outcomes: this._outcomes
        };
    }

    public with(overrides: {actors?: Array<string>; operations?: Array<string>; outcomes?: Array<Target>}): RelationDetailInput_Delegation {
        return new RelationDetailInput_Delegation(
            'actors' in overrides ? overrides.actors! : this._actors,
            'operations' in overrides ? overrides.operations! : this._operations,
            'outcomes' in overrides ? overrides.outcomes! : this._outcomes
        );
    }

    public static fromPlain(obj: {actors: Array<string>; operations: Array<string>; outcomes: Array<Target>}): RelationDetailInput_Delegation {
        return new RelationDetailInput_Delegation(
            obj.actors,
            obj.operations,
            obj.outcomes
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Delegation.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Delegation.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Delegation'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Delegation.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_Delegation.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_Delegation.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_Delegation.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Delegation.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_Delegation_JsonCodec {
        return RelationDetailInput_Delegation_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_Delegation_UEBACodec {
        return RelationDetailInput_Delegation_UEBACodec.instance
    }
}

export class RelationDetailInput_Delegation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Delegation): unknown {
        if (this !== RelationDetailInput_Delegation_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_Delegation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "actors": Array.from(value.actors),
            "operations": Array.from(value.operations),
            "outcomes": Array.from(value.outcomes).map(item => Target_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_Delegation {
        if (this !== RelationDetailInput_Delegation_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_Delegation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_Delegation (
            (obj["actors"] as unknown[]).map(item => item as string),
            (obj["operations"] as unknown[]).map(item => item as string),
            (obj["outcomes"] as unknown[]).map(item => Target_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Delegation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Delegation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Delegation'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Delegation_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Delegation_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Delegation_JsonCodec())
    public static get instance(): RelationDetailInput_Delegation_JsonCodec {
        return RelationDetailInput_Delegation_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_Delegation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Delegation, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_Delegation_UEBACodec.lazyInstance.value) {
            RelationDetailInput_Delegation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.actors).length);
            for (const item of value.actors) {
                BinTools.writeString(buffer, item);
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
                BinTools.writeI32(buffer, Array.from(value.operations).length);
            for (const item of value.operations) {
                BinTools.writeString(buffer, item);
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
                BinTools.writeI32(buffer, Array.from(value.outcomes).length);
            for (const item of value.outcomes) {
                Target_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.actors).length);
            for (const item of value.actors) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeI32(writer, Array.from(value.operations).length);
            for (const item of value.operations) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeI32(writer, Array.from(value.outcomes).length);
            for (const item of value.outcomes) {
                Target_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_Delegation {
        if (this !== RelationDetailInput_Delegation_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_Delegation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const actors = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const operations = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const outcomes = Array.from({ length: BinTools.readCount(reader) }, () => Target_UEBACodec.instance.decode(ctx, reader));
        return new RelationDetailInput_Delegation(
            actors,
            operations,
            outcomes,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Delegation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Delegation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Delegation'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Delegation_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Delegation_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Delegation_UEBACodec())
    public static get instance(): RelationDetailInput_Delegation_UEBACodec {
        return RelationDetailInput_Delegation_UEBACodec.lazyInstance.value
    }
}

export class RelationDetailInput_Adoption implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#Adoption' as const;
    private readonly _presentationId: string;
    private readonly _origin: AdoptionOrigin;
    private readonly _response: Target;
    private readonly _selection: PresentedSelectionInput;

    constructor(presentationId: string, origin: AdoptionOrigin, response: Target, selection: PresentedSelectionInput) {
        this._presentationId = presentationId
        this._origin = origin
        this._response = response
        this._selection = selection
    }

    public get presentationId(): string {
        return this._presentationId;
    }
    public get origin(): AdoptionOrigin {
        return this._origin;
    }
    public get response(): Target {
        return this._response;
    }
    public get selection(): PresentedSelectionInput {
        return this._selection;
    }

    public toJSON(): Record<string, unknown> {
        return {
            presentationId: this._presentationId,
            origin: this._origin,
            response: this._response,
            selection: this._selection
        };
    }

    public with(overrides: {presentationId?: string; origin?: AdoptionOrigin; response?: Target; selection?: PresentedSelectionInput}): RelationDetailInput_Adoption {
        return new RelationDetailInput_Adoption(
            'presentationId' in overrides ? overrides.presentationId! : this._presentationId,
            'origin' in overrides ? overrides.origin! : this._origin,
            'response' in overrides ? overrides.response! : this._response,
            'selection' in overrides ? overrides.selection! : this._selection
        );
    }

    public static fromPlain(obj: {presentationId: string; origin: AdoptionOrigin; response: Target; selection: PresentedSelectionInput}): RelationDetailInput_Adoption {
        return new RelationDetailInput_Adoption(
            obj.presentationId,
            obj.origin,
            obj.response,
            obj.selection
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Adoption.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Adoption.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Adoption'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Adoption.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_Adoption.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_Adoption.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_Adoption.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Adoption.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_Adoption_JsonCodec {
        return RelationDetailInput_Adoption_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_Adoption_UEBACodec {
        return RelationDetailInput_Adoption_UEBACodec.instance
    }
}

export class RelationDetailInput_Adoption_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Adoption): unknown {
        if (this !== RelationDetailInput_Adoption_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_Adoption_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "presentationId": value.presentationId,
            "origin": AdoptionOrigin_JsonCodec.instance.encode(BaboonCodecContext.Default, value.origin),
            "response": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.response),
            "selection": PresentedSelectionInput_JsonCodec.instance.encode(BaboonCodecContext.Default, value.selection),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_Adoption {
        if (this !== RelationDetailInput_Adoption_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_Adoption_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_Adoption (
            obj["presentationId"] as string,
            AdoptionOrigin_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["origin"]),
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["response"]),
            PresentedSelectionInput_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["selection"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Adoption_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Adoption_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Adoption'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Adoption_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Adoption_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Adoption_JsonCodec())
    public static get instance(): RelationDetailInput_Adoption_JsonCodec {
        return RelationDetailInput_Adoption_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_Adoption_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_Adoption, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_Adoption_UEBACodec.lazyInstance.value) {
            RelationDetailInput_Adoption_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.presentationId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                AdoptionOrigin_UEBACodec.instance.encode(ctx, value.origin, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Target_UEBACodec.instance.encode(ctx, value.response, buffer);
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
                PresentedSelectionInput_UEBACodec.instance.encode(ctx, value.selection, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.presentationId);
            AdoptionOrigin_UEBACodec.instance.encode(ctx, value.origin, writer);
            Target_UEBACodec.instance.encode(ctx, value.response, writer);
            PresentedSelectionInput_UEBACodec.instance.encode(ctx, value.selection, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_Adoption {
        if (this !== RelationDetailInput_Adoption_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_Adoption_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const presentationId = BinTools.readUuid(reader);
        const origin = AdoptionOrigin_UEBACodec.instance.decode(ctx, reader);
        const response = Target_UEBACodec.instance.decode(ctx, reader);
        const selection = PresentedSelectionInput_UEBACodec.instance.decode(ctx, reader);
        return new RelationDetailInput_Adoption(
            presentationId,
            origin,
            response,
            selection,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_Adoption_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_Adoption_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#Adoption'
    public baboonTypeIdentifier() {
        return RelationDetailInput_Adoption_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_Adoption_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_Adoption_UEBACodec())
    public static get instance(): RelationDetailInput_Adoption_UEBACodec {
        return RelationDetailInput_Adoption_UEBACodec.lazyInstance.value
    }
}

export class RelationDetailInput_AssessmentUse implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#RelationDetailInput]#AssessmentUse' as const;
    private readonly _requirement: Target;
    private readonly _disposition: AssessmentUseDisposition;
    private readonly _basis: Array<Target>;

    constructor(requirement: Target, disposition: AssessmentUseDisposition, basis: Array<Target>) {
        this._requirement = requirement
        this._disposition = disposition
        this._basis = basis
    }

    public get requirement(): Target {
        return this._requirement;
    }
    public get disposition(): AssessmentUseDisposition {
        return this._disposition;
    }
    public get basis(): Array<Target> {
        return this._basis;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requirement: this._requirement,
            disposition: this._disposition,
            basis: this._basis
        };
    }

    public with(overrides: {requirement?: Target; disposition?: AssessmentUseDisposition; basis?: Array<Target>}): RelationDetailInput_AssessmentUse {
        return new RelationDetailInput_AssessmentUse(
            'requirement' in overrides ? overrides.requirement! : this._requirement,
            'disposition' in overrides ? overrides.disposition! : this._disposition,
            'basis' in overrides ? overrides.basis! : this._basis
        );
    }

    public static fromPlain(obj: {requirement: Target; disposition: AssessmentUseDisposition; basis: Array<Target>}): RelationDetailInput_AssessmentUse {
        return new RelationDetailInput_AssessmentUse(
            obj.requirement,
            obj.disposition,
            obj.basis
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_AssessmentUse.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_AssessmentUse.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#AssessmentUse'
    public baboonTypeIdentifier() {
        return RelationDetailInput_AssessmentUse.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RelationDetailInput_AssessmentUse.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RelationDetailInput_AssessmentUse.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RelationDetailInput_AssessmentUse.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_AssessmentUse.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): RelationDetailInput_AssessmentUse_JsonCodec {
        return RelationDetailInput_AssessmentUse_JsonCodec.instance
    }
    public static binCodec(): RelationDetailInput_AssessmentUse_UEBACodec {
        return RelationDetailInput_AssessmentUse_UEBACodec.instance
    }
}

export class RelationDetailInput_AssessmentUse_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_AssessmentUse): unknown {
        if (this !== RelationDetailInput_AssessmentUse_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_AssessmentUse_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requirement": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.requirement),
            "disposition": AssessmentUseDisposition_JsonCodec.instance.encode(BaboonCodecContext.Default, value.disposition),
            "basis": Array.from(value.basis).map(item => Target_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput_AssessmentUse {
        if (this !== RelationDetailInput_AssessmentUse_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_AssessmentUse_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RelationDetailInput_AssessmentUse (
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["requirement"]),
            AssessmentUseDisposition_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["disposition"]),
            (obj["basis"] as unknown[]).map(item => Target_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_AssessmentUse_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_AssessmentUse_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#AssessmentUse'
    public baboonTypeIdentifier() {
        return RelationDetailInput_AssessmentUse_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_AssessmentUse_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_AssessmentUse_JsonCodec())
    public static get instance(): RelationDetailInput_AssessmentUse_JsonCodec {
        return RelationDetailInput_AssessmentUse_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_AssessmentUse_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput_AssessmentUse, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_AssessmentUse_UEBACodec.lazyInstance.value) {
            RelationDetailInput_AssessmentUse_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Target_UEBACodec.instance.encode(ctx, value.requirement, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                AssessmentUseDisposition_UEBACodec.instance.encode(ctx, value.disposition, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Target_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Target_UEBACodec.instance.encode(ctx, value.requirement, writer);
            AssessmentUseDisposition_UEBACodec.instance.encode(ctx, value.disposition, writer);
            BinTools.writeI32(writer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Target_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput_AssessmentUse {
        if (this !== RelationDetailInput_AssessmentUse_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_AssessmentUse_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requirement = Target_UEBACodec.instance.decode(ctx, reader);
        const disposition = AssessmentUseDisposition_UEBACodec.instance.decode(ctx, reader);
        const basis = Array.from({ length: BinTools.readCount(reader) }, () => Target_UEBACodec.instance.decode(ctx, reader));
        return new RelationDetailInput_AssessmentUse(
            requirement,
            disposition,
            basis,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_AssessmentUse_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_AssessmentUse_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#RelationDetailInput]#AssessmentUse'
    public baboonTypeIdentifier() {
        return RelationDetailInput_AssessmentUse_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_AssessmentUse_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_AssessmentUse_UEBACodec())
    public static get instance(): RelationDetailInput_AssessmentUse_UEBACodec {
        return RelationDetailInput_AssessmentUse_UEBACodec.lazyInstance.value
    }
}


export class RelationDetailInput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput): unknown {
        if (this !== RelationDetailInput_JsonCodec.lazyInstance.value) {
          return RelationDetailInput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof RelationDetailInput_Empty) {
                return { "Empty": RelationDetailInput_Empty_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof RelationDetailInput_Dependency) {
                return { "Dependency": RelationDetailInput_Dependency_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof RelationDetailInput_PlanRequirement) {
                return { "PlanRequirement": RelationDetailInput_PlanRequirement_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof RelationDetailInput_Decomposition) {
                return { "Decomposition": RelationDetailInput_Decomposition_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof RelationDetailInput_Delegation) {
                return { "Delegation": RelationDetailInput_Delegation_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof RelationDetailInput_Adoption) {
                return { "Adoption": RelationDetailInput_Adoption_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof RelationDetailInput_AssessmentUse) {
                return { "AssessmentUse": RelationDetailInput_AssessmentUse_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationDetailInput {
        if (this !== RelationDetailInput_JsonCodec .lazyInstance.value) {
            return RelationDetailInput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Empty": return RelationDetailInput_Empty_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Dependency": return RelationDetailInput_Dependency_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PlanRequirement": return RelationDetailInput_PlanRequirement_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Decomposition": return RelationDetailInput_Decomposition_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Delegation": return RelationDetailInput_Delegation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Adoption": return RelationDetailInput_Adoption_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "AssessmentUse": return RelationDetailInput_AssessmentUse_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonTypeIdentifier() {
        return RelationDetailInput_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_JsonCodec())
    public static get instance(): RelationDetailInput_JsonCodec {
        return RelationDetailInput_JsonCodec.lazyInstance.value
    }
}

export class RelationDetailInput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationDetailInput, writer: BaboonBinWriter): void {
        if (this !== RelationDetailInput_UEBACodec.lazyInstance.value) {
            RelationDetailInput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof RelationDetailInput_Empty) {
                BinTools.writeByte(writer, 0);
                RelationDetailInput_Empty_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof RelationDetailInput_Dependency) {
                BinTools.writeByte(writer, 1);
                RelationDetailInput_Dependency_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof RelationDetailInput_PlanRequirement) {
                BinTools.writeByte(writer, 2);
                RelationDetailInput_PlanRequirement_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof RelationDetailInput_Decomposition) {
                BinTools.writeByte(writer, 3);
                RelationDetailInput_Decomposition_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof RelationDetailInput_Delegation) {
                BinTools.writeByte(writer, 4);
                RelationDetailInput_Delegation_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof RelationDetailInput_Adoption) {
                BinTools.writeByte(writer, 5);
                RelationDetailInput_Adoption_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof RelationDetailInput_AssessmentUse) {
                BinTools.writeByte(writer, 6);
                RelationDetailInput_AssessmentUse_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationDetailInput {
        if (this !== RelationDetailInput_UEBACodec .lazyInstance.value) {
            return RelationDetailInput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return RelationDetailInput_Empty_UEBACodec.instance.decode(ctx, reader)
                case 1: return RelationDetailInput_Dependency_UEBACodec.instance.decode(ctx, reader)
                case 2: return RelationDetailInput_PlanRequirement_UEBACodec.instance.decode(ctx, reader)
                case 3: return RelationDetailInput_Decomposition_UEBACodec.instance.decode(ctx, reader)
                case 4: return RelationDetailInput_Delegation_UEBACodec.instance.decode(ctx, reader)
                case 5: return RelationDetailInput_Adoption_UEBACodec.instance.decode(ctx, reader)
                case 6: return RelationDetailInput_AssessmentUse_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationDetailInput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationDetailInput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonTypeIdentifier() {
        return RelationDetailInput_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#RelationDetailInput'
    public baboonAdtTypeIdentifier() {
        return RelationDetailInput_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationDetailInput_UEBACodec())
    public static get instance(): RelationDetailInput_UEBACodec {
        return RelationDetailInput_UEBACodec.lazyInstance.value
    }
}