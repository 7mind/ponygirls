import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Acceptance, Acceptance_JsonCodec, Acceptance_UEBACodec} from './Acceptance.js'
import {Assessment, Assessment_JsonCodec, Assessment_UEBACodec} from './Assessment.js'
import {ConflictState, ConflictState_JsonCodec, ConflictState_UEBACodec} from './ConflictState.js'
import {Correction, Correction_JsonCodec, Correction_UEBACodec} from './Correction.js'
import {Escalation, Escalation_JsonCodec, Escalation_UEBACodec} from './Escalation.js'
import {Execution, Execution_JsonCodec, Execution_UEBACodec} from './Execution.js'
import {Force, Force_JsonCodec, Force_UEBACodec} from './Force.js'
import {Modality, Modality_JsonCodec, Modality_UEBACodec} from './Modality.js'
import {Polarity, Polarity_JsonCodec, Polarity_UEBACodec} from './Polarity.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'
import {SourceDescriptor, SourceDescriptor_JsonCodec, SourceDescriptor_UEBACodec} from './SourceDescriptor.js'

export type Content = Content_Outcome | Content_Constraint | Content_Task | Content_Statement | Content_Hypothesis | Content_Defect | Content_Question | Content_Decision | Content_Review | Content_Source | Content_Artifact | Content_Conflict

export const Content = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'ontology.api',
    BaboonTypeIdentifier: 'ontology.api/:#Content',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'ontology.api/:#Content',
    jsonCodec(): Content_JsonCodec {
        return Content_JsonCodec.instance
    },
    binCodec(): Content_UEBACodec {
        return Content_UEBACodec.instance
    }
} as const

export class Content_Outcome implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Outcome' as const;
    private readonly _text: string;
    private readonly _acceptance: Acceptance;
    private readonly _force: Force;

    constructor(text: string, acceptance: Acceptance, force: Force) {
        this._text = text
        this._acceptance = acceptance
        this._force = force
    }

    public get text(): string {
        return this._text;
    }
    public get acceptance(): Acceptance {
        return this._acceptance;
    }
    public get force(): Force {
        return this._force;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            acceptance: this._acceptance,
            force: this._force
        };
    }

    public with(overrides: {text?: string; acceptance?: Acceptance; force?: Force}): Content_Outcome {
        return new Content_Outcome(
            'text' in overrides ? overrides.text! : this._text,
            'acceptance' in overrides ? overrides.acceptance! : this._acceptance,
            'force' in overrides ? overrides.force! : this._force
        );
    }

    public static fromPlain(obj: {text: string; acceptance: Acceptance; force: Force}): Content_Outcome {
        return new Content_Outcome(
            obj.text,
            obj.acceptance,
            obj.force
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Outcome.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Outcome.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Outcome'
    public baboonTypeIdentifier() {
        return Content_Outcome.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Outcome.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Outcome.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Outcome.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Outcome.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Outcome_JsonCodec {
        return Content_Outcome_JsonCodec.instance
    }
    public static binCodec(): Content_Outcome_UEBACodec {
        return Content_Outcome_UEBACodec.instance
    }
}

export class Content_Outcome_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Outcome): unknown {
        if (this !== Content_Outcome_JsonCodec.lazyInstance.value) {
          return Content_Outcome_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "acceptance": Acceptance_JsonCodec.instance.encode(BaboonCodecContext.Default, value.acceptance),
            "force": Force_JsonCodec.instance.encode(BaboonCodecContext.Default, value.force),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Outcome {
        if (this !== Content_Outcome_JsonCodec .lazyInstance.value) {
            return Content_Outcome_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Outcome (
            obj["text"] as string,
            Acceptance_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["acceptance"]),
            Force_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["force"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Outcome_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Outcome_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Outcome'
    public baboonTypeIdentifier() {
        return Content_Outcome_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Outcome_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Outcome_JsonCodec())
    public static get instance(): Content_Outcome_JsonCodec {
        return Content_Outcome_JsonCodec.lazyInstance.value
    }
}

export class Content_Outcome_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Outcome, writer: BaboonBinWriter): void {
        if (this !== Content_Outcome_UEBACodec.lazyInstance.value) {
            Content_Outcome_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                Acceptance_UEBACodec.instance.encode(ctx, value.acceptance, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Force_UEBACodec.instance.encode(ctx, value.force, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            Acceptance_UEBACodec.instance.encode(ctx, value.acceptance, writer);
            Force_UEBACodec.instance.encode(ctx, value.force, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Outcome {
        if (this !== Content_Outcome_UEBACodec .lazyInstance.value) {
            return Content_Outcome_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const acceptance = Acceptance_UEBACodec.instance.decode(ctx, reader);
        const force = Force_UEBACodec.instance.decode(ctx, reader);
        return new Content_Outcome(
            text,
            acceptance,
            force,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Outcome_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Outcome_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Outcome'
    public baboonTypeIdentifier() {
        return Content_Outcome_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Outcome_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Outcome_UEBACodec())
    public static get instance(): Content_Outcome_UEBACodec {
        return Content_Outcome_UEBACodec.lazyInstance.value
    }
}

export class Content_Constraint implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Constraint' as const;
    private readonly _text: string;
    private readonly _polarity: Polarity;
    private readonly _force: Force;

    constructor(text: string, polarity: Polarity, force: Force) {
        this._text = text
        this._polarity = polarity
        this._force = force
    }

    public get text(): string {
        return this._text;
    }
    public get polarity(): Polarity {
        return this._polarity;
    }
    public get force(): Force {
        return this._force;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            polarity: this._polarity,
            force: this._force
        };
    }

    public with(overrides: {text?: string; polarity?: Polarity; force?: Force}): Content_Constraint {
        return new Content_Constraint(
            'text' in overrides ? overrides.text! : this._text,
            'polarity' in overrides ? overrides.polarity! : this._polarity,
            'force' in overrides ? overrides.force! : this._force
        );
    }

    public static fromPlain(obj: {text: string; polarity: Polarity; force: Force}): Content_Constraint {
        return new Content_Constraint(
            obj.text,
            obj.polarity,
            obj.force
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Constraint.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Constraint.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Constraint'
    public baboonTypeIdentifier() {
        return Content_Constraint.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Constraint.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Constraint.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Constraint.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Constraint.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Constraint_JsonCodec {
        return Content_Constraint_JsonCodec.instance
    }
    public static binCodec(): Content_Constraint_UEBACodec {
        return Content_Constraint_UEBACodec.instance
    }
}

export class Content_Constraint_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Constraint): unknown {
        if (this !== Content_Constraint_JsonCodec.lazyInstance.value) {
          return Content_Constraint_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "polarity": Polarity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.polarity),
            "force": Force_JsonCodec.instance.encode(BaboonCodecContext.Default, value.force),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Constraint {
        if (this !== Content_Constraint_JsonCodec .lazyInstance.value) {
            return Content_Constraint_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Constraint (
            obj["text"] as string,
            Polarity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["polarity"]),
            Force_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["force"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Constraint_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Constraint_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Constraint'
    public baboonTypeIdentifier() {
        return Content_Constraint_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Constraint_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Constraint_JsonCodec())
    public static get instance(): Content_Constraint_JsonCodec {
        return Content_Constraint_JsonCodec.lazyInstance.value
    }
}

export class Content_Constraint_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Constraint, writer: BaboonBinWriter): void {
        if (this !== Content_Constraint_UEBACodec.lazyInstance.value) {
            Content_Constraint_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Polarity_UEBACodec.instance.encode(ctx, value.polarity, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                Force_UEBACodec.instance.encode(ctx, value.force, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            Polarity_UEBACodec.instance.encode(ctx, value.polarity, writer);
            Force_UEBACodec.instance.encode(ctx, value.force, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Constraint {
        if (this !== Content_Constraint_UEBACodec .lazyInstance.value) {
            return Content_Constraint_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const polarity = Polarity_UEBACodec.instance.decode(ctx, reader);
        const force = Force_UEBACodec.instance.decode(ctx, reader);
        return new Content_Constraint(
            text,
            polarity,
            force,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Constraint_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Constraint_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Constraint'
    public baboonTypeIdentifier() {
        return Content_Constraint_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Constraint_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Constraint_UEBACodec())
    public static get instance(): Content_Constraint_UEBACodec {
        return Content_Constraint_UEBACodec.lazyInstance.value
    }
}

export class Content_Task implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Task' as const;
    private readonly _text: string;
    private readonly _acceptance: Acceptance;
    private readonly _execution: Execution;

    constructor(text: string, acceptance: Acceptance, execution: Execution) {
        this._text = text
        this._acceptance = acceptance
        this._execution = execution
    }

    public get text(): string {
        return this._text;
    }
    public get acceptance(): Acceptance {
        return this._acceptance;
    }
    public get execution(): Execution {
        return this._execution;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            acceptance: this._acceptance,
            execution: this._execution
        };
    }

    public with(overrides: {text?: string; acceptance?: Acceptance; execution?: Execution}): Content_Task {
        return new Content_Task(
            'text' in overrides ? overrides.text! : this._text,
            'acceptance' in overrides ? overrides.acceptance! : this._acceptance,
            'execution' in overrides ? overrides.execution! : this._execution
        );
    }

    public static fromPlain(obj: {text: string; acceptance: Acceptance; execution: Execution}): Content_Task {
        return new Content_Task(
            obj.text,
            obj.acceptance,
            obj.execution
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Task.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Task.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Task'
    public baboonTypeIdentifier() {
        return Content_Task.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Task.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Task.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Task.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Task.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Task_JsonCodec {
        return Content_Task_JsonCodec.instance
    }
    public static binCodec(): Content_Task_UEBACodec {
        return Content_Task_UEBACodec.instance
    }
}

export class Content_Task_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Task): unknown {
        if (this !== Content_Task_JsonCodec.lazyInstance.value) {
          return Content_Task_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "acceptance": Acceptance_JsonCodec.instance.encode(BaboonCodecContext.Default, value.acceptance),
            "execution": Execution_JsonCodec.instance.encode(BaboonCodecContext.Default, value.execution),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Task {
        if (this !== Content_Task_JsonCodec .lazyInstance.value) {
            return Content_Task_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Task (
            obj["text"] as string,
            Acceptance_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["acceptance"]),
            Execution_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["execution"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Task_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Task_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Task'
    public baboonTypeIdentifier() {
        return Content_Task_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Task_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Task_JsonCodec())
    public static get instance(): Content_Task_JsonCodec {
        return Content_Task_JsonCodec.lazyInstance.value
    }
}

export class Content_Task_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Task, writer: BaboonBinWriter): void {
        if (this !== Content_Task_UEBACodec.lazyInstance.value) {
            Content_Task_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                Acceptance_UEBACodec.instance.encode(ctx, value.acceptance, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Execution_UEBACodec.instance.encode(ctx, value.execution, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            Acceptance_UEBACodec.instance.encode(ctx, value.acceptance, writer);
            Execution_UEBACodec.instance.encode(ctx, value.execution, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Task {
        if (this !== Content_Task_UEBACodec .lazyInstance.value) {
            return Content_Task_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const acceptance = Acceptance_UEBACodec.instance.decode(ctx, reader);
        const execution = Execution_UEBACodec.instance.decode(ctx, reader);
        return new Content_Task(
            text,
            acceptance,
            execution,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Task_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Task_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Task'
    public baboonTypeIdentifier() {
        return Content_Task_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Task_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Task_UEBACodec())
    public static get instance(): Content_Task_UEBACodec {
        return Content_Task_UEBACodec.lazyInstance.value
    }
}

export class Content_Statement implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Statement' as const;
    private readonly _text: string;
    private readonly _modality: Modality;

    constructor(text: string, modality: Modality) {
        this._text = text
        this._modality = modality
    }

    public get text(): string {
        return this._text;
    }
    public get modality(): Modality {
        return this._modality;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            modality: this._modality
        };
    }

    public with(overrides: {text?: string; modality?: Modality}): Content_Statement {
        return new Content_Statement(
            'text' in overrides ? overrides.text! : this._text,
            'modality' in overrides ? overrides.modality! : this._modality
        );
    }

    public static fromPlain(obj: {text: string; modality: Modality}): Content_Statement {
        return new Content_Statement(
            obj.text,
            obj.modality
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Statement.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Statement.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Statement'
    public baboonTypeIdentifier() {
        return Content_Statement.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Statement.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Statement.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Statement.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Statement.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Statement_JsonCodec {
        return Content_Statement_JsonCodec.instance
    }
    public static binCodec(): Content_Statement_UEBACodec {
        return Content_Statement_UEBACodec.instance
    }
}

export class Content_Statement_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Statement): unknown {
        if (this !== Content_Statement_JsonCodec.lazyInstance.value) {
          return Content_Statement_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "modality": Modality_JsonCodec.instance.encode(BaboonCodecContext.Default, value.modality),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Statement {
        if (this !== Content_Statement_JsonCodec .lazyInstance.value) {
            return Content_Statement_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Statement (
            obj["text"] as string,
            Modality_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["modality"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Statement_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Statement_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Statement'
    public baboonTypeIdentifier() {
        return Content_Statement_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Statement_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Statement_JsonCodec())
    public static get instance(): Content_Statement_JsonCodec {
        return Content_Statement_JsonCodec.lazyInstance.value
    }
}

export class Content_Statement_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Statement, writer: BaboonBinWriter): void {
        if (this !== Content_Statement_UEBACodec.lazyInstance.value) {
            Content_Statement_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Modality_UEBACodec.instance.encode(ctx, value.modality, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            Modality_UEBACodec.instance.encode(ctx, value.modality, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Statement {
        if (this !== Content_Statement_UEBACodec .lazyInstance.value) {
            return Content_Statement_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const modality = Modality_UEBACodec.instance.decode(ctx, reader);
        return new Content_Statement(
            text,
            modality,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Statement_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Statement_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Statement'
    public baboonTypeIdentifier() {
        return Content_Statement_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Statement_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Statement_UEBACodec())
    public static get instance(): Content_Statement_UEBACodec {
        return Content_Statement_UEBACodec.lazyInstance.value
    }
}

export class Content_Hypothesis implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Hypothesis' as const;
    private readonly _text: string;
    private readonly _prediction: string;

    constructor(text: string, prediction: string) {
        this._text = text
        this._prediction = prediction
    }

    public get text(): string {
        return this._text;
    }
    public get prediction(): string {
        return this._prediction;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            prediction: this._prediction
        };
    }

    public with(overrides: {text?: string; prediction?: string}): Content_Hypothesis {
        return new Content_Hypothesis(
            'text' in overrides ? overrides.text! : this._text,
            'prediction' in overrides ? overrides.prediction! : this._prediction
        );
    }

    public static fromPlain(obj: {text: string; prediction: string}): Content_Hypothesis {
        return new Content_Hypothesis(
            obj.text,
            obj.prediction
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Hypothesis.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Hypothesis.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Hypothesis'
    public baboonTypeIdentifier() {
        return Content_Hypothesis.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Hypothesis.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Hypothesis.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Hypothesis.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Hypothesis.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Hypothesis_JsonCodec {
        return Content_Hypothesis_JsonCodec.instance
    }
    public static binCodec(): Content_Hypothesis_UEBACodec {
        return Content_Hypothesis_UEBACodec.instance
    }
}

export class Content_Hypothesis_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Hypothesis): unknown {
        if (this !== Content_Hypothesis_JsonCodec.lazyInstance.value) {
          return Content_Hypothesis_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "prediction": value.prediction,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Hypothesis {
        if (this !== Content_Hypothesis_JsonCodec .lazyInstance.value) {
            return Content_Hypothesis_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Hypothesis (
            obj["text"] as string,
            obj["prediction"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Hypothesis_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Hypothesis_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Hypothesis'
    public baboonTypeIdentifier() {
        return Content_Hypothesis_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Hypothesis_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Hypothesis_JsonCodec())
    public static get instance(): Content_Hypothesis_JsonCodec {
        return Content_Hypothesis_JsonCodec.lazyInstance.value
    }
}

export class Content_Hypothesis_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Hypothesis, writer: BaboonBinWriter): void {
        if (this !== Content_Hypothesis_UEBACodec.lazyInstance.value) {
            Content_Hypothesis_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeString(buffer, value.prediction);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeString(writer, value.prediction);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Hypothesis {
        if (this !== Content_Hypothesis_UEBACodec .lazyInstance.value) {
            return Content_Hypothesis_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const prediction = BinTools.readString(reader);
        return new Content_Hypothesis(
            text,
            prediction,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Hypothesis_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Hypothesis_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Hypothesis'
    public baboonTypeIdentifier() {
        return Content_Hypothesis_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Hypothesis_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Hypothesis_UEBACodec())
    public static get instance(): Content_Hypothesis_UEBACodec {
        return Content_Hypothesis_UEBACodec.lazyInstance.value
    }
}

export class Content_Defect implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Defect' as const;
    private readonly _text: string;
    private readonly _observed: string;
    private readonly _expected: string;
    private readonly _reproduction: string;
    private readonly _affected: Array<Ref>;
    private readonly _correction: Correction;

    constructor(text: string, observed: string, expected: string, reproduction: string, affected: Array<Ref>, correction: Correction) {
        this._text = text
        this._observed = observed
        this._expected = expected
        this._reproduction = reproduction
        this._affected = affected
        this._correction = correction
    }

    public get text(): string {
        return this._text;
    }
    public get observed(): string {
        return this._observed;
    }
    public get expected(): string {
        return this._expected;
    }
    public get reproduction(): string {
        return this._reproduction;
    }
    public get affected(): Array<Ref> {
        return this._affected;
    }
    public get correction(): Correction {
        return this._correction;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            observed: this._observed,
            expected: this._expected,
            reproduction: this._reproduction,
            affected: this._affected,
            correction: this._correction
        };
    }

    public with(overrides: {text?: string; observed?: string; expected?: string; reproduction?: string; affected?: Array<Ref>; correction?: Correction}): Content_Defect {
        return new Content_Defect(
            'text' in overrides ? overrides.text! : this._text,
            'observed' in overrides ? overrides.observed! : this._observed,
            'expected' in overrides ? overrides.expected! : this._expected,
            'reproduction' in overrides ? overrides.reproduction! : this._reproduction,
            'affected' in overrides ? overrides.affected! : this._affected,
            'correction' in overrides ? overrides.correction! : this._correction
        );
    }

    public static fromPlain(obj: {text: string; observed: string; expected: string; reproduction: string; affected: Array<Ref>; correction: Correction}): Content_Defect {
        return new Content_Defect(
            obj.text,
            obj.observed,
            obj.expected,
            obj.reproduction,
            obj.affected,
            obj.correction
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Defect.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Defect.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Defect'
    public baboonTypeIdentifier() {
        return Content_Defect.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Defect.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Defect.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Defect.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Defect.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Defect_JsonCodec {
        return Content_Defect_JsonCodec.instance
    }
    public static binCodec(): Content_Defect_UEBACodec {
        return Content_Defect_UEBACodec.instance
    }
}

export class Content_Defect_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Defect): unknown {
        if (this !== Content_Defect_JsonCodec.lazyInstance.value) {
          return Content_Defect_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "observed": value.observed,
            "expected": value.expected,
            "reproduction": value.reproduction,
            "affected": Array.from(value.affected).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "correction": Correction_JsonCodec.instance.encode(BaboonCodecContext.Default, value.correction),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Defect {
        if (this !== Content_Defect_JsonCodec .lazyInstance.value) {
            return Content_Defect_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Defect (
            obj["text"] as string,
            obj["observed"] as string,
            obj["expected"] as string,
            obj["reproduction"] as string,
            (obj["affected"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            Correction_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["correction"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Defect_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Defect_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Defect'
    public baboonTypeIdentifier() {
        return Content_Defect_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Defect_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Defect_JsonCodec())
    public static get instance(): Content_Defect_JsonCodec {
        return Content_Defect_JsonCodec.lazyInstance.value
    }
}

export class Content_Defect_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Defect, writer: BaboonBinWriter): void {
        if (this !== Content_Defect_UEBACodec.lazyInstance.value) {
            Content_Defect_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeString(buffer, value.observed);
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
                BinTools.writeString(buffer, value.expected);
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
                BinTools.writeString(buffer, value.reproduction);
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
                BinTools.writeI32(buffer, Array.from(value.affected).length);
            for (const item of value.affected) {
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
                
                Correction_UEBACodec.instance.encode(ctx, value.correction, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeString(writer, value.observed);
            BinTools.writeString(writer, value.expected);
            BinTools.writeString(writer, value.reproduction);
            BinTools.writeI32(writer, Array.from(value.affected).length);
            for (const item of value.affected) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            Correction_UEBACodec.instance.encode(ctx, value.correction, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Defect {
        if (this !== Content_Defect_UEBACodec .lazyInstance.value) {
            return Content_Defect_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const observed = BinTools.readString(reader);
        const expected = BinTools.readString(reader);
        const reproduction = BinTools.readString(reader);
        const affected = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const correction = Correction_UEBACodec.instance.decode(ctx, reader);
        return new Content_Defect(
            text,
            observed,
            expected,
            reproduction,
            affected,
            correction,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Defect_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Defect_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Defect'
    public baboonTypeIdentifier() {
        return Content_Defect_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Defect_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Defect_UEBACodec())
    public static get instance(): Content_Defect_UEBACodec {
        return Content_Defect_UEBACodec.lazyInstance.value
    }
}

export class Content_Question implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Question' as const;
    private readonly _text: string;
    private readonly _alternatives: Array<string>;
    private readonly _answer: string | undefined;
    private readonly _escalation: Escalation;

    constructor(text: string, alternatives: Array<string>, answer: string | undefined, escalation: Escalation) {
        this._text = text
        this._alternatives = alternatives
        this._answer = answer
        this._escalation = escalation
    }

    public get text(): string {
        return this._text;
    }
    public get alternatives(): Array<string> {
        return this._alternatives;
    }
    public get answer(): string | undefined {
        return this._answer;
    }
    public get escalation(): Escalation {
        return this._escalation;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            alternatives: this._alternatives,
            answer: this._answer !== undefined ? this._answer : undefined,
            escalation: this._escalation
        };
    }

    public with(overrides: {text?: string; alternatives?: Array<string>; answer?: string | undefined; escalation?: Escalation}): Content_Question {
        return new Content_Question(
            'text' in overrides ? overrides.text! : this._text,
            'alternatives' in overrides ? overrides.alternatives! : this._alternatives,
            'answer' in overrides ? overrides.answer! : this._answer,
            'escalation' in overrides ? overrides.escalation! : this._escalation
        );
    }

    public static fromPlain(obj: {text: string; alternatives: Array<string>; answer: string | undefined; escalation: Escalation}): Content_Question {
        return new Content_Question(
            obj.text,
            obj.alternatives,
            obj.answer,
            obj.escalation
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Question.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Question.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Question'
    public baboonTypeIdentifier() {
        return Content_Question.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Question.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Question.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Question.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Question.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Question_JsonCodec {
        return Content_Question_JsonCodec.instance
    }
    public static binCodec(): Content_Question_UEBACodec {
        return Content_Question_UEBACodec.instance
    }
}

export class Content_Question_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Question): unknown {
        if (this !== Content_Question_JsonCodec.lazyInstance.value) {
          return Content_Question_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "alternatives": Array.from(value.alternatives),
            "answer": value.answer === undefined ? null : value.answer,
            "escalation": Escalation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.escalation),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Question {
        if (this !== Content_Question_JsonCodec .lazyInstance.value) {
            return Content_Question_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Question (
            obj["text"] as string,
            (obj["alternatives"] as unknown[]).map(item => item as string),
            obj["answer"] === undefined || obj["answer"] === null ? undefined : obj["answer"] === undefined || obj["answer"] === null ? undefined : obj["answer"] as string,
            Escalation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["escalation"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Question_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Question_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Question'
    public baboonTypeIdentifier() {
        return Content_Question_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Question_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Question_JsonCodec())
    public static get instance(): Content_Question_JsonCodec {
        return Content_Question_JsonCodec.lazyInstance.value
    }
}

export class Content_Question_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Question, writer: BaboonBinWriter): void {
        if (this !== Content_Question_UEBACodec.lazyInstance.value) {
            Content_Question_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeI32(buffer, Array.from(value.alternatives).length);
            for (const item of value.alternatives) {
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
                if (value.answer === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.answer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Escalation_UEBACodec.instance.encode(ctx, value.escalation, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeI32(writer, Array.from(value.alternatives).length);
            for (const item of value.alternatives) {
                BinTools.writeString(writer, item);
            }
            if (value.answer === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.answer);
            }
            Escalation_UEBACodec.instance.encode(ctx, value.escalation, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Question {
        if (this !== Content_Question_UEBACodec .lazyInstance.value) {
            return Content_Question_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const alternatives = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const answer = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const escalation = Escalation_UEBACodec.instance.decode(ctx, reader);
        return new Content_Question(
            text,
            alternatives,
            answer,
            escalation,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Question_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Question_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Question'
    public baboonTypeIdentifier() {
        return Content_Question_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Question_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Question_UEBACodec())
    public static get instance(): Content_Question_UEBACodec {
        return Content_Question_UEBACodec.lazyInstance.value
    }
}

export class Content_Decision implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Decision' as const;
    private readonly _text: string;
    private readonly _alternatives: Array<string>;
    private readonly _rationale: string;

    constructor(text: string, alternatives: Array<string>, rationale: string) {
        this._text = text
        this._alternatives = alternatives
        this._rationale = rationale
    }

    public get text(): string {
        return this._text;
    }
    public get alternatives(): Array<string> {
        return this._alternatives;
    }
    public get rationale(): string {
        return this._rationale;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            alternatives: this._alternatives,
            rationale: this._rationale
        };
    }

    public with(overrides: {text?: string; alternatives?: Array<string>; rationale?: string}): Content_Decision {
        return new Content_Decision(
            'text' in overrides ? overrides.text! : this._text,
            'alternatives' in overrides ? overrides.alternatives! : this._alternatives,
            'rationale' in overrides ? overrides.rationale! : this._rationale
        );
    }

    public static fromPlain(obj: {text: string; alternatives: Array<string>; rationale: string}): Content_Decision {
        return new Content_Decision(
            obj.text,
            obj.alternatives,
            obj.rationale
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Decision.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Decision.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Decision'
    public baboonTypeIdentifier() {
        return Content_Decision.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Decision.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Decision.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Decision.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Decision.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Decision_JsonCodec {
        return Content_Decision_JsonCodec.instance
    }
    public static binCodec(): Content_Decision_UEBACodec {
        return Content_Decision_UEBACodec.instance
    }
}

export class Content_Decision_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Decision): unknown {
        if (this !== Content_Decision_JsonCodec.lazyInstance.value) {
          return Content_Decision_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "alternatives": Array.from(value.alternatives),
            "rationale": value.rationale,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Decision {
        if (this !== Content_Decision_JsonCodec .lazyInstance.value) {
            return Content_Decision_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Decision (
            obj["text"] as string,
            (obj["alternatives"] as unknown[]).map(item => item as string),
            obj["rationale"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Decision_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Decision_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Decision'
    public baboonTypeIdentifier() {
        return Content_Decision_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Decision_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Decision_JsonCodec())
    public static get instance(): Content_Decision_JsonCodec {
        return Content_Decision_JsonCodec.lazyInstance.value
    }
}

export class Content_Decision_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Decision, writer: BaboonBinWriter): void {
        if (this !== Content_Decision_UEBACodec.lazyInstance.value) {
            Content_Decision_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeI32(buffer, Array.from(value.alternatives).length);
            for (const item of value.alternatives) {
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
                BinTools.writeString(buffer, value.rationale);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeI32(writer, Array.from(value.alternatives).length);
            for (const item of value.alternatives) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeString(writer, value.rationale);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Decision {
        if (this !== Content_Decision_UEBACodec .lazyInstance.value) {
            return Content_Decision_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const alternatives = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const rationale = BinTools.readString(reader);
        return new Content_Decision(
            text,
            alternatives,
            rationale,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Decision_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Decision_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Decision'
    public baboonTypeIdentifier() {
        return Content_Decision_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Decision_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Decision_UEBACodec())
    public static get instance(): Content_Decision_UEBACodec {
        return Content_Decision_UEBACodec.lazyInstance.value
    }
}

export class Content_Review implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Review' as const;
    private readonly _text: string;
    private readonly _findings: Array<string>;
    private readonly _subjects: Array<Ref>;
    private readonly _basis: Array<Ref>;
    private readonly _uncertainty: string;
    private readonly _assessment: Assessment;

    constructor(text: string, findings: Array<string>, subjects: Array<Ref>, basis: Array<Ref>, uncertainty: string, assessment: Assessment) {
        this._text = text
        this._findings = findings
        this._subjects = subjects
        this._basis = basis
        this._uncertainty = uncertainty
        this._assessment = assessment
    }

    public get text(): string {
        return this._text;
    }
    public get findings(): Array<string> {
        return this._findings;
    }
    public get subjects(): Array<Ref> {
        return this._subjects;
    }
    public get basis(): Array<Ref> {
        return this._basis;
    }
    public get uncertainty(): string {
        return this._uncertainty;
    }
    public get assessment(): Assessment {
        return this._assessment;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            findings: this._findings,
            subjects: this._subjects,
            basis: this._basis,
            uncertainty: this._uncertainty,
            assessment: this._assessment
        };
    }

    public with(overrides: {text?: string; findings?: Array<string>; subjects?: Array<Ref>; basis?: Array<Ref>; uncertainty?: string; assessment?: Assessment}): Content_Review {
        return new Content_Review(
            'text' in overrides ? overrides.text! : this._text,
            'findings' in overrides ? overrides.findings! : this._findings,
            'subjects' in overrides ? overrides.subjects! : this._subjects,
            'basis' in overrides ? overrides.basis! : this._basis,
            'uncertainty' in overrides ? overrides.uncertainty! : this._uncertainty,
            'assessment' in overrides ? overrides.assessment! : this._assessment
        );
    }

    public static fromPlain(obj: {text: string; findings: Array<string>; subjects: Array<Ref>; basis: Array<Ref>; uncertainty: string; assessment: Assessment}): Content_Review {
        return new Content_Review(
            obj.text,
            obj.findings,
            obj.subjects,
            obj.basis,
            obj.uncertainty,
            obj.assessment
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Review.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Review.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Review'
    public baboonTypeIdentifier() {
        return Content_Review.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Review.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Review.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Review.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Review.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Review_JsonCodec {
        return Content_Review_JsonCodec.instance
    }
    public static binCodec(): Content_Review_UEBACodec {
        return Content_Review_UEBACodec.instance
    }
}

export class Content_Review_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Review): unknown {
        if (this !== Content_Review_JsonCodec.lazyInstance.value) {
          return Content_Review_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "findings": Array.from(value.findings),
            "subjects": Array.from(value.subjects).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "basis": Array.from(value.basis).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "uncertainty": value.uncertainty,
            "assessment": Assessment_JsonCodec.instance.encode(BaboonCodecContext.Default, value.assessment),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Review {
        if (this !== Content_Review_JsonCodec .lazyInstance.value) {
            return Content_Review_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Review (
            obj["text"] as string,
            (obj["findings"] as unknown[]).map(item => item as string),
            (obj["subjects"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["basis"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["uncertainty"] as string,
            Assessment_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["assessment"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Review_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Review_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Review'
    public baboonTypeIdentifier() {
        return Content_Review_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Review_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Review_JsonCodec())
    public static get instance(): Content_Review_JsonCodec {
        return Content_Review_JsonCodec.lazyInstance.value
    }
}

export class Content_Review_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Review, writer: BaboonBinWriter): void {
        if (this !== Content_Review_UEBACodec.lazyInstance.value) {
            Content_Review_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeI32(buffer, Array.from(value.findings).length);
            for (const item of value.findings) {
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
                BinTools.writeI32(buffer, Array.from(value.subjects).length);
            for (const item of value.subjects) {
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
                BinTools.writeI32(buffer, Array.from(value.basis).length);
            for (const item of value.basis) {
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
                
                Assessment_UEBACodec.instance.encode(ctx, value.assessment, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeI32(writer, Array.from(value.findings).length);
            for (const item of value.findings) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeI32(writer, Array.from(value.subjects).length);
            for (const item of value.subjects) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.basis).length);
            for (const item of value.basis) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeString(writer, value.uncertainty);
            Assessment_UEBACodec.instance.encode(ctx, value.assessment, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Review {
        if (this !== Content_Review_UEBACodec .lazyInstance.value) {
            return Content_Review_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const findings = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const subjects = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const basis = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const uncertainty = BinTools.readString(reader);
        const assessment = Assessment_UEBACodec.instance.decode(ctx, reader);
        return new Content_Review(
            text,
            findings,
            subjects,
            basis,
            uncertainty,
            assessment,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Review_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Review_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Review'
    public baboonTypeIdentifier() {
        return Content_Review_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Review_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Review_UEBACodec())
    public static get instance(): Content_Review_UEBACodec {
        return Content_Review_UEBACodec.lazyInstance.value
    }
}

export class Content_Source implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Source' as const;
    private readonly _text: string;
    private readonly _context: Array<Ref>;
    private readonly _rawDigest: string;
    private readonly _descriptor: SourceDescriptor;

    constructor(text: string, context: Array<Ref>, rawDigest: string, descriptor: SourceDescriptor) {
        this._text = text
        this._context = context
        this._rawDigest = rawDigest
        this._descriptor = descriptor
    }

    public get text(): string {
        return this._text;
    }
    public get context(): Array<Ref> {
        return this._context;
    }
    public get rawDigest(): string {
        return this._rawDigest;
    }
    public get descriptor(): SourceDescriptor {
        return this._descriptor;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            context: this._context,
            rawDigest: this._rawDigest,
            descriptor: this._descriptor
        };
    }

    public with(overrides: {text?: string; context?: Array<Ref>; rawDigest?: string; descriptor?: SourceDescriptor}): Content_Source {
        return new Content_Source(
            'text' in overrides ? overrides.text! : this._text,
            'context' in overrides ? overrides.context! : this._context,
            'rawDigest' in overrides ? overrides.rawDigest! : this._rawDigest,
            'descriptor' in overrides ? overrides.descriptor! : this._descriptor
        );
    }

    public static fromPlain(obj: {text: string; context: Array<Ref>; rawDigest: string; descriptor: SourceDescriptor}): Content_Source {
        return new Content_Source(
            obj.text,
            obj.context,
            obj.rawDigest,
            obj.descriptor
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Source.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Source.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Source'
    public baboonTypeIdentifier() {
        return Content_Source.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Source.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Source.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Source.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Source.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Source_JsonCodec {
        return Content_Source_JsonCodec.instance
    }
    public static binCodec(): Content_Source_UEBACodec {
        return Content_Source_UEBACodec.instance
    }
}

export class Content_Source_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Source): unknown {
        if (this !== Content_Source_JsonCodec.lazyInstance.value) {
          return Content_Source_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "context": Array.from(value.context).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "rawDigest": value.rawDigest,
            "descriptor": SourceDescriptor_JsonCodec.instance.encode(BaboonCodecContext.Default, value.descriptor),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Source {
        if (this !== Content_Source_JsonCodec .lazyInstance.value) {
            return Content_Source_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Source (
            obj["text"] as string,
            (obj["context"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["rawDigest"] as string,
            SourceDescriptor_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["descriptor"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Source_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Source_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Source'
    public baboonTypeIdentifier() {
        return Content_Source_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Source_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Source_JsonCodec())
    public static get instance(): Content_Source_JsonCodec {
        return Content_Source_JsonCodec.lazyInstance.value
    }
}

export class Content_Source_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Source, writer: BaboonBinWriter): void {
        if (this !== Content_Source_UEBACodec.lazyInstance.value) {
            Content_Source_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeI32(buffer, Array.from(value.context).length);
            for (const item of value.context) {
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
                BinTools.writeString(buffer, value.rawDigest);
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
                SourceDescriptor_UEBACodec.instance.encode(ctx, value.descriptor, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeI32(writer, Array.from(value.context).length);
            for (const item of value.context) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeString(writer, value.rawDigest);
            SourceDescriptor_UEBACodec.instance.encode(ctx, value.descriptor, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Source {
        if (this !== Content_Source_UEBACodec .lazyInstance.value) {
            return Content_Source_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const context = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const rawDigest = BinTools.readString(reader);
        const descriptor = SourceDescriptor_UEBACodec.instance.decode(ctx, reader);
        return new Content_Source(
            text,
            context,
            rawDigest,
            descriptor,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Source_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Source_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Source'
    public baboonTypeIdentifier() {
        return Content_Source_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Source_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Source_UEBACodec())
    public static get instance(): Content_Source_UEBACodec {
        return Content_Source_UEBACodec.lazyInstance.value
    }
}

export class Content_Artifact implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Artifact' as const;
    private readonly _text: string;
    private readonly _digest: string;
    private readonly _mediaType: string;
    private readonly _locator: string;
    private readonly _generation: bigint;

    constructor(text: string, digest: string, mediaType: string, locator: string, generation: bigint) {
        this._text = text
        this._digest = digest
        this._mediaType = mediaType
        this._locator = locator
        this._generation = generation
    }

    public get text(): string {
        return this._text;
    }
    public get digest(): string {
        return this._digest;
    }
    public get mediaType(): string {
        return this._mediaType;
    }
    public get locator(): string {
        return this._locator;
    }
    public get generation(): bigint {
        return this._generation;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            digest: this._digest,
            mediaType: this._mediaType,
            locator: this._locator,
            generation: this._generation
        };
    }

    public with(overrides: {text?: string; digest?: string; mediaType?: string; locator?: string; generation?: bigint}): Content_Artifact {
        return new Content_Artifact(
            'text' in overrides ? overrides.text! : this._text,
            'digest' in overrides ? overrides.digest! : this._digest,
            'mediaType' in overrides ? overrides.mediaType! : this._mediaType,
            'locator' in overrides ? overrides.locator! : this._locator,
            'generation' in overrides ? overrides.generation! : this._generation
        );
    }

    public static fromPlain(obj: {text: string; digest: string; mediaType: string; locator: string; generation: bigint}): Content_Artifact {
        return new Content_Artifact(
            obj.text,
            obj.digest,
            obj.mediaType,
            obj.locator,
            obj.generation
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Artifact.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Artifact.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Artifact'
    public baboonTypeIdentifier() {
        return Content_Artifact.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Artifact.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Artifact.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Artifact.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Artifact.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Artifact_JsonCodec {
        return Content_Artifact_JsonCodec.instance
    }
    public static binCodec(): Content_Artifact_UEBACodec {
        return Content_Artifact_UEBACodec.instance
    }
}

export class Content_Artifact_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Artifact): unknown {
        if (this !== Content_Artifact_JsonCodec.lazyInstance.value) {
          return Content_Artifact_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "digest": value.digest,
            "mediaType": value.mediaType,
            "locator": value.locator,
            "generation": value.generation.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Artifact {
        if (this !== Content_Artifact_JsonCodec .lazyInstance.value) {
            return Content_Artifact_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Artifact (
            obj["text"] as string,
            obj["digest"] as string,
            obj["mediaType"] as string,
            obj["locator"] as string,
            BaboonJsonDecode.i64(obj["generation"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Artifact_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Artifact_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Artifact'
    public baboonTypeIdentifier() {
        return Content_Artifact_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Artifact_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Artifact_JsonCodec())
    public static get instance(): Content_Artifact_JsonCodec {
        return Content_Artifact_JsonCodec.lazyInstance.value
    }
}

export class Content_Artifact_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Artifact, writer: BaboonBinWriter): void {
        if (this !== Content_Artifact_UEBACodec.lazyInstance.value) {
            Content_Artifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeString(buffer, value.digest);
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
                BinTools.writeString(buffer, value.mediaType);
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
                BinTools.writeString(buffer, value.locator);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.generation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeString(writer, value.digest);
            BinTools.writeString(writer, value.mediaType);
            BinTools.writeString(writer, value.locator);
            BinTools.writeI64(writer, value.generation);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Artifact {
        if (this !== Content_Artifact_UEBACodec .lazyInstance.value) {
            return Content_Artifact_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const digest = BinTools.readString(reader);
        const mediaType = BinTools.readString(reader);
        const locator = BinTools.readString(reader);
        const generation = BinTools.readI64(reader);
        return new Content_Artifact(
            text,
            digest,
            mediaType,
            locator,
            generation,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Artifact_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Artifact_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Artifact'
    public baboonTypeIdentifier() {
        return Content_Artifact_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Artifact_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Artifact_UEBACodec())
    public static get instance(): Content_Artifact_UEBACodec {
        return Content_Artifact_UEBACodec.lazyInstance.value
    }
}

export class Content_Conflict implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'ontology.api/[ontology.api/:#Content]#Conflict' as const;
    private readonly _text: string;
    private readonly _subjects: Array<Ref>;
    private readonly _status: ConflictState;
    private readonly _resolution: string | undefined;
    private readonly _uncertainty: string;

    constructor(text: string, subjects: Array<Ref>, status: ConflictState, resolution: string | undefined, uncertainty: string) {
        this._text = text
        this._subjects = subjects
        this._status = status
        this._resolution = resolution
        this._uncertainty = uncertainty
    }

    public get text(): string {
        return this._text;
    }
    public get subjects(): Array<Ref> {
        return this._subjects;
    }
    public get status(): ConflictState {
        return this._status;
    }
    public get resolution(): string | undefined {
        return this._resolution;
    }
    public get uncertainty(): string {
        return this._uncertainty;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            subjects: this._subjects,
            status: this._status,
            resolution: this._resolution !== undefined ? this._resolution : undefined,
            uncertainty: this._uncertainty
        };
    }

    public with(overrides: {text?: string; subjects?: Array<Ref>; status?: ConflictState; resolution?: string | undefined; uncertainty?: string}): Content_Conflict {
        return new Content_Conflict(
            'text' in overrides ? overrides.text! : this._text,
            'subjects' in overrides ? overrides.subjects! : this._subjects,
            'status' in overrides ? overrides.status! : this._status,
            'resolution' in overrides ? overrides.resolution! : this._resolution,
            'uncertainty' in overrides ? overrides.uncertainty! : this._uncertainty
        );
    }

    public static fromPlain(obj: {text: string; subjects: Array<Ref>; status: ConflictState; resolution: string | undefined; uncertainty: string}): Content_Conflict {
        return new Content_Conflict(
            obj.text,
            obj.subjects,
            obj.status,
            obj.resolution,
            obj.uncertainty
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Conflict.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Conflict.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Conflict'
    public baboonTypeIdentifier() {
        return Content_Conflict.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Content_Conflict.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Content_Conflict.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Content_Conflict.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Conflict.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Content_Conflict_JsonCodec {
        return Content_Conflict_JsonCodec.instance
    }
    public static binCodec(): Content_Conflict_UEBACodec {
        return Content_Conflict_UEBACodec.instance
    }
}

export class Content_Conflict_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content_Conflict): unknown {
        if (this !== Content_Conflict_JsonCodec.lazyInstance.value) {
          return Content_Conflict_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "subjects": Array.from(value.subjects).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "status": ConflictState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.status),
            "resolution": value.resolution === undefined ? null : value.resolution,
            "uncertainty": value.uncertainty,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content_Conflict {
        if (this !== Content_Conflict_JsonCodec .lazyInstance.value) {
            return Content_Conflict_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Content_Conflict (
            obj["text"] as string,
            (obj["subjects"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            ConflictState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["status"]),
            obj["resolution"] === undefined || obj["resolution"] === null ? undefined : obj["resolution"] === undefined || obj["resolution"] === null ? undefined : obj["resolution"] as string,
            obj["uncertainty"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Conflict_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Conflict_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Conflict'
    public baboonTypeIdentifier() {
        return Content_Conflict_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Conflict_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Conflict_JsonCodec())
    public static get instance(): Content_Conflict_JsonCodec {
        return Content_Conflict_JsonCodec.lazyInstance.value
    }
}

export class Content_Conflict_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content_Conflict, writer: BaboonBinWriter): void {
        if (this !== Content_Conflict_UEBACodec.lazyInstance.value) {
            Content_Conflict_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeI32(buffer, Array.from(value.subjects).length);
            for (const item of value.subjects) {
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
                
                ConflictState_UEBACodec.instance.encode(ctx, value.status, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                BinTools.writeString(buffer, value.uncertainty);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeI32(writer, Array.from(value.subjects).length);
            for (const item of value.subjects) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            ConflictState_UEBACodec.instance.encode(ctx, value.status, writer);
            if (value.resolution === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.resolution);
            }
            BinTools.writeString(writer, value.uncertainty);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content_Conflict {
        if (this !== Content_Conflict_UEBACodec .lazyInstance.value) {
            return Content_Conflict_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const subjects = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const status = ConflictState_UEBACodec.instance.decode(ctx, reader);
        const resolution = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const uncertainty = BinTools.readString(reader);
        return new Content_Conflict(
            text,
            subjects,
            status,
            resolution,
            uncertainty,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_Conflict_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_Conflict_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/[ontology.api/:#Content]#Conflict'
    public baboonTypeIdentifier() {
        return Content_Conflict_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_Conflict_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_Conflict_UEBACodec())
    public static get instance(): Content_Conflict_UEBACodec {
        return Content_Conflict_UEBACodec.lazyInstance.value
    }
}


export class Content_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Content): unknown {
        if (this !== Content_JsonCodec.lazyInstance.value) {
          return Content_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Content_Outcome) {
                return { "Outcome": Content_Outcome_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Constraint) {
                return { "Constraint": Content_Constraint_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Task) {
                return { "Task": Content_Task_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Statement) {
                return { "Statement": Content_Statement_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Hypothesis) {
                return { "Hypothesis": Content_Hypothesis_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Defect) {
                return { "Defect": Content_Defect_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Question) {
                return { "Question": Content_Question_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Decision) {
                return { "Decision": Content_Decision_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Review) {
                return { "Review": Content_Review_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Source) {
                return { "Source": Content_Source_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Artifact) {
                return { "Artifact": Content_Artifact_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Content_Conflict) {
                return { "Conflict": Content_Conflict_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Content {
        if (this !== Content_JsonCodec .lazyInstance.value) {
            return Content_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Outcome": return Content_Outcome_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Constraint": return Content_Constraint_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Task": return Content_Task_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Statement": return Content_Statement_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Hypothesis": return Content_Hypothesis_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Defect": return Content_Defect_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Question": return Content_Question_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Decision": return Content_Decision_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Review": return Content_Review_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Source": return Content_Source_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Artifact": return Content_Artifact_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Conflict": return Content_Conflict_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Content'
    public baboonTypeIdentifier() {
        return Content_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_JsonCodec())
    public static get instance(): Content_JsonCodec {
        return Content_JsonCodec.lazyInstance.value
    }
}

export class Content_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Content, writer: BaboonBinWriter): void {
        if (this !== Content_UEBACodec.lazyInstance.value) {
            Content_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Content_Outcome) {
                BinTools.writeByte(writer, 0);
                Content_Outcome_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Constraint) {
                BinTools.writeByte(writer, 1);
                Content_Constraint_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Task) {
                BinTools.writeByte(writer, 2);
                Content_Task_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Statement) {
                BinTools.writeByte(writer, 3);
                Content_Statement_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Hypothesis) {
                BinTools.writeByte(writer, 4);
                Content_Hypothesis_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Defect) {
                BinTools.writeByte(writer, 5);
                Content_Defect_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Question) {
                BinTools.writeByte(writer, 6);
                Content_Question_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Decision) {
                BinTools.writeByte(writer, 7);
                Content_Decision_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Review) {
                BinTools.writeByte(writer, 8);
                Content_Review_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Source) {
                BinTools.writeByte(writer, 9);
                Content_Source_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Artifact) {
                BinTools.writeByte(writer, 10);
                Content_Artifact_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Content_Conflict) {
                BinTools.writeByte(writer, 11);
                Content_Conflict_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Content {
        if (this !== Content_UEBACodec .lazyInstance.value) {
            return Content_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Content_Outcome_UEBACodec.instance.decode(ctx, reader)
                case 1: return Content_Constraint_UEBACodec.instance.decode(ctx, reader)
                case 2: return Content_Task_UEBACodec.instance.decode(ctx, reader)
                case 3: return Content_Statement_UEBACodec.instance.decode(ctx, reader)
                case 4: return Content_Hypothesis_UEBACodec.instance.decode(ctx, reader)
                case 5: return Content_Defect_UEBACodec.instance.decode(ctx, reader)
                case 6: return Content_Question_UEBACodec.instance.decode(ctx, reader)
                case 7: return Content_Decision_UEBACodec.instance.decode(ctx, reader)
                case 8: return Content_Review_UEBACodec.instance.decode(ctx, reader)
                case 9: return Content_Source_UEBACodec.instance.decode(ctx, reader)
                case 10: return Content_Artifact_UEBACodec.instance.decode(ctx, reader)
                case 11: return Content_Conflict_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Content_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Content_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Content'
    public baboonTypeIdentifier() {
        return Content_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'ontology.api/:#Content'
    public baboonAdtTypeIdentifier() {
        return Content_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Content_UEBACodec())
    public static get instance(): Content_UEBACodec {
        return Content_UEBACodec.lazyInstance.value
    }
}