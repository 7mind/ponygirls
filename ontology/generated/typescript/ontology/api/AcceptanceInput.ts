import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Target, Target_JsonCodec, Target_UEBACodec} from './Target.js'

export class AcceptanceInput implements BaboonGeneratedLatest {
    private readonly _clauses: Array<string>;
    private readonly _question: Target | undefined;

    constructor(clauses: Array<string>, question: Target | undefined) {
        this._clauses = clauses
        this._question = question
    }

    public get clauses(): Array<string> {
        return this._clauses;
    }
    public get question(): Target | undefined {
        return this._question;
    }

    public toJSON(): Record<string, unknown> {
        return {
            clauses: this._clauses,
            question: this._question !== undefined ? this._question : undefined
        };
    }

    public with(overrides: {clauses?: Array<string>; question?: Target | undefined}): AcceptanceInput {
        return new AcceptanceInput(
            'clauses' in overrides ? overrides.clauses! : this._clauses,
            'question' in overrides ? overrides.question! : this._question
        );
    }

    public static fromPlain(obj: {clauses: Array<string>; question: Target | undefined}): AcceptanceInput {
        return new AcceptanceInput(
            obj.clauses,
            obj.question
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AcceptanceInput.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AcceptanceInput.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AcceptanceInput'
    public baboonTypeIdentifier() {
        return AcceptanceInput.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return AcceptanceInput.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return AcceptanceInput.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return AcceptanceInput.BaboonMinReaderVersions
    }
    public static jsonCodec(): AcceptanceInput_JsonCodec {
        return AcceptanceInput_JsonCodec.instance
    }
    public static binCodec(): AcceptanceInput_UEBACodec {
        return AcceptanceInput_UEBACodec.instance
    }
}

export class AcceptanceInput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AcceptanceInput): unknown {
        if (this !== AcceptanceInput_JsonCodec.lazyInstance.value) {
          return AcceptanceInput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "clauses": Array.from(value.clauses),
            "question": value.question === undefined ? null : Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.question),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AcceptanceInput {
        if (this !== AcceptanceInput_JsonCodec .lazyInstance.value) {
            return AcceptanceInput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AcceptanceInput (
            (obj["clauses"] as unknown[]).map(item => item as string),
            obj["question"] === undefined || obj["question"] === null ? undefined : obj["question"] === undefined || obj["question"] === null ? undefined : Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["question"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AcceptanceInput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AcceptanceInput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AcceptanceInput'
    public baboonTypeIdentifier() {
        return AcceptanceInput_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AcceptanceInput_JsonCodec())
    public static get instance(): AcceptanceInput_JsonCodec {
        return AcceptanceInput_JsonCodec.lazyInstance.value
    }
}

export class AcceptanceInput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AcceptanceInput, writer: BaboonBinWriter): void {
        if (this !== AcceptanceInput_UEBACodec.lazyInstance.value) {
            AcceptanceInput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.clauses).length);
            for (const item of value.clauses) {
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
                if (value.question === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Target_UEBACodec.instance.encode(ctx, value.question, buffer);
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
            BinTools.writeI32(writer, Array.from(value.clauses).length);
            for (const item of value.clauses) {
                BinTools.writeString(writer, item);
            }
            if (value.question === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Target_UEBACodec.instance.encode(ctx, value.question, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AcceptanceInput {
        if (this !== AcceptanceInput_UEBACodec .lazyInstance.value) {
            return AcceptanceInput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const clauses = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const question = (!BinTools.readBool(reader) ? undefined : Target_UEBACodec.instance.decode(ctx, reader));
        return new AcceptanceInput(
            clauses,
            question,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AcceptanceInput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AcceptanceInput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AcceptanceInput'
    public baboonTypeIdentifier() {
        return AcceptanceInput_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AcceptanceInput_UEBACodec())
    public static get instance(): AcceptanceInput_UEBACodec {
        return AcceptanceInput_UEBACodec.lazyInstance.value
    }
}